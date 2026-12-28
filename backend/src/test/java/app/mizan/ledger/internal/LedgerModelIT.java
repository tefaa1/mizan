package app.mizan.ledger.internal;

import static app.mizan.platform.tenancy.TestTenants.asSystem;
import static app.mizan.platform.tenancy.TestTenants.owner;
import static org.assertj.core.api.Assertions.assertThat;

import app.mizan.ledger.JournalComposer.BySystemKey;
import app.mizan.ledger.JournalComposer.LineDraft;
import app.mizan.ledger.JournalComposer.Overflow;
import app.mizan.ledger.JournalKind;
import app.mizan.ledger.LineKind;
import app.mizan.ledger.Side;
import app.mizan.ledger.TestBooks;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;

/**
 * Model-based test of the posting pipeline (docs/spec/ledger.md 9.4-9.9): 1,000 seeded random sequences of journals
 * (open, grow, settle with and without overflow, over-settle, reverse) go through {@link PostingService} into the
 * real database, and a small Java reference ledger, written from the spec, predicts every outcome: which journals post,
 * which fail with which code, every open item's balance and side, and the overflow balances. The database triggers
 * check balance and periods on every statement; the invariant report must stay clean. A failure prints its seed.
 */
@app.mizan.platform.tenancy.PlatformDataTest
class LedgerModelIT {

    static final int SEQUENCES = 1_000;
    static final long BASE_SEED = 20_261_101L;
    static final LocalDate DAY = LocalDate.of(2026, 11, 15);

    @Autowired
    ApplicationContext context;

    @Autowired
    PostingService posting;

    // ------------------------------------------------------------------ the reference ledger

    /** One movement on a key (after the walk). */
    record Move(String account, String key, long amount) {
    }

    /** The reference: items per (account, key), their fixed side, and the overflow totals. */
    static final class Reference {

        final Map<String, Long> balance = new HashMap<>();
        final Map<String, Side> side = new HashMap<>();

        long balance(String account, String key) {
            return balance.getOrDefault(account + "|" + key, 0L);
        }

        /**
         * Walks one journal's keyed lines; returns the resulting movements, or null when a line would cross zero.
         * Lines: (account, key, amount, overflow account, overflow key, normal side).
         */
        List<Move> walk(List<Object[]> lines) {
            Map<String, Long> b = new HashMap<>(balance);
            Map<String, Side> s = new HashMap<>(side);
            List<Move> moves = new ArrayList<>();
            for (Object[] l : lines) {
                String account = (String) l[0];
                String key = (String) l[1];
                long a = (Long) l[2];
                String overflowAccount = (String) l[3];
                String overflowKey = (String) l[4];
                Side normal = (Side) l[5];
                String id = account + "|" + key;
                long bal = b.getOrDefault(id, 0L);
                Side moving = a > 0 ? Side.DEBIT : Side.CREDIT;
                long keep;
                long over;
                if (bal == 0) {
                    Side expected = s.get(id) != null ? s.get(id) : overflowAccount != null ? normal : moving;
                    if (moving == expected) {
                        keep = a;
                        over = 0;
                    } else if (overflowAccount != null) {
                        keep = 0;
                        over = a;
                    } else {
                        return null;
                    }
                } else if (moving == (bal > 0 ? Side.DEBIT : Side.CREDIT) || Math.abs(a) <= Math.abs(bal)) {
                    keep = a;
                    over = 0;
                } else if (overflowAccount != null) {
                    keep = -bal;
                    over = a + bal;
                } else {
                    return null;
                }
                if (keep != 0) {
                    s.putIfAbsent(id, keep > 0 ? Side.DEBIT : Side.CREDIT);
                    b.merge(id, keep, Long::sum);
                    moves.add(new Move(account, key, keep));
                }
                if (over != 0) {
                    if (overflowKey != null) {
                        String oid = overflowAccount + "|" + overflowKey;
                        long ob = b.getOrDefault(oid, 0L);
                        Side os = s.get(oid);
                        Side om = over > 0 ? Side.DEBIT : Side.CREDIT;
                        if (ob != 0 && Side.of(ob) != om && Math.abs(over) > Math.abs(ob)) {
                            return null;
                        }
                        if (ob == 0 && os != null && os != om) {
                            return null;
                        }
                        s.putIfAbsent(oid, om);
                        b.merge(oid, over, Long::sum);
                    }
                    moves.add(new Move(overflowAccount, overflowKey, over));
                }
            }
            balance.clear();
            balance.putAll(b);
            side.clear();
            side.putAll(s);
            return moves;
        }
    }

    // ------------------------------------------------------------------ the test

    @Test
    void thousandRandomSequencesMatchTheReferenceLedger() {
        TestBooks books = TestBooks.install(context);
        UUID entity = books.entity();
        int journals = 0;
        int failures = 0;
        for (int seq = 0; seq < SEQUENCES; seq++) {
            long seed = BASE_SEED + seq;
            try {
                int[] counts = runSequence(books, seed, seq);
                journals += counts[0];
                failures += counts[1];
            } catch (AssertionError | RuntimeException e) {
                throw new AssertionError("model-based ledger test failed for seed " + seed
                        + " (rerun with BASE_SEED = " + seed + ", SEQUENCES = 1): " + e.getMessage(), e);
            }
        }
        assertThat(journals).as("journals posted").isGreaterThan(SEQUENCES * 2);
        assertThat(failures).as("expected failures exercised").isGreaterThan(SEQUENCES / 10);
        assertThat(books.ledgerInvariants()).allSatisfy((check, violations) ->
                assertThat(violations).as(check).isIn(0L, null));
        assertThat(owner().sql("select count(*) from ledger.journal where entity_id = :e")
                .param("e", entity).query(Long.class).single()).isEqualTo(journals);
    }

    /** One sequence in one transaction; returns {journals posted, journals refused}. */
    int[] runSequence(TestBooks books, long seed, int seq) {
        Random r = new Random(seed);
        Reference ref = new Reference();
        String overpay = "OVERPAY:MODEL:S" + seq;
        List<String> keys = List.of("SHIPMENT:M" + seq + "A", "SHIPMENT:M" + seq + "B", "SHIPMENT:M" + seq + "C");
        Map<UUID, List<Object[]>> postedLines = new HashMap<>();
        List<UUID> reversible = new ArrayList<>();
        int ops = 3 + r.nextInt(8);
        int[] counts = new int[2];
        asSystem(books.transactions(), books.tenant(), status -> {
            for (int op = 0; op < ops; op++) {
                int kind = r.nextInt(10);
                PostingService.Batch batch = posting.batch(books.tenant());
                List<Object[]> keyed;
                List<LineDraft> drafts = new ArrayList<>();
                PostingService.Header header;
                UUID target = null;
                if (kind >= 8 && !reversible.isEmpty()) {
                    target = reversible.get(r.nextInt(reversible.size()));
                    keyed = new ArrayList<>();
                    for (Object[] l : postedLines.get(target)) {
                        keyed.add(new Object[] {l[0], l[1], -(Long) l[2], null, null, l[5]});
                    }
                    header = header(books, JournalKind.REVERSAL, "reverse");
                    batch.addReversal(header, target);
                } else {
                    String key = keys.get(r.nextInt(keys.size()));
                    long amount = 100 * (1 + r.nextInt(50));
                    boolean credit = kind >= 3;
                    boolean overflow = credit && r.nextInt(3) > 0;
                    long a = credit ? -amount : amount;
                    keyed = new ArrayList<>();
                    keyed.add(new Object[] {"CASH_AT_COURIER", key, a, overflow ? "PROVIDER_PAYABLE" : null,
                            overflow ? overpay : null, Side.DEBIT});
                    drafts.add(new LineDraft(new BySystemKey("CASH_AT_COURIER"), null, a, null, key,
                            overflow ? new Overflow(new BySystemKey("PROVIDER_PAYABLE"), overpay) : null, null, null,
                            LineKind.NORMAL, null, null));
                    drafts.add(LineDraft.of(new BySystemKey("SALES"), -a, null));
                    header = header(books, JournalKind.RULE, "model");
                    batch.add(header, drafts, null);
                }
                List<Move> moves = ref.walk(keyed);
                batch.write();
                PostingService.Item item = batch.items().getFirst();
                if (moves == null) {
                    assertThat(item.failure()).as("op %d (kind %d) should fail", op, kind).isPresent();
                    assertThat(item.failure().get().code()).isIn("open_item_would_cross_zero",
                            "reversal_would_cross_zero");
                    counts[1]++;
                } else {
                    assertThat(item.failure()).as("op %d (kind %d)", op, kind).isEmpty();
                    PostingService.PreparedJournal journal = item.journal().orElseThrow();
                    counts[0]++;
                    if (target == null) {
                        List<Object[]> lines = new ArrayList<>();
                        for (Move m : moves) {
                            if (m.key() != null) {
                                lines.add(new Object[] {m.account(), m.key(), m.amount(), null, null,
                                        m.account().equals("CASH_AT_COURIER") ? Side.DEBIT : Side.CREDIT});
                            }
                        }
                        postedLines.put(journal.id(), lines);
                        reversible.add(journal.id());
                    } else {
                        reversible.remove(target);
                    }
                    long keyedMoves = moves.stream().filter(m -> m.key() != null).count();
                    assertThat(journal.lines().stream().filter(l -> l.openItemKey() != null).count())
                            .isEqualTo(keyedMoves);
                }
            }
            return null;
        });
        // the database's open items equal the reference (read after the commit)
        for (String key : keys) {
            assertThat(Objects.requireNonNullElse(item(books, key), 0L)).as(key)
                    .isEqualTo(ref.balance("CASH_AT_COURIER", key));
        }
        assertThat(Objects.requireNonNullElse(item(books, overpay), 0L)).as(overpay)
                .isEqualTo(ref.balance("PROVIDER_PAYABLE", overpay));
        return counts;
    }

    static PostingService.Header header(TestBooks books, JournalKind kind, String description) {
        return new PostingService.Header(books.entity(), kind, "ledger", "model", null, null, null, null, null,
                null, description, DAY, false, null);
    }

    static Long item(TestBooks books, String key) {
        return owner().sql("select balance_minor from ledger.open_item where entity_id = :e and item_key = :k")
                .param("e", books.entity()).param("k", key).query(Long.class).optional().orElse(null);
    }
}
