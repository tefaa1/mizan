package app.mizan.ledger.internal;

import app.mizan.ledger.JournalComposer;
import app.mizan.ledger.JournalKind;
import app.mizan.ledger.LineKind;
import app.mizan.ledger.OpenItemKeys;
import app.mizan.ledger.PeriodKind;
import app.mizan.ledger.PeriodStatus;
import app.mizan.ledger.Side;
import app.mizan.ledger.SystemAccounts;
import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.time.AppClock;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Writes journals (docs/spec/ledger.md 9.4-9.9): resolves and validates draft lines, routes each journal to its period,
 * converts foreign amounts, walks the open items (splitting crossings to the line's overflow) and inserts every journal,
 * posting and open-item delta of a batch with ONE set-based statement. Callers run it inside their transaction (the
 * posting worker, the model test, R2 commands); a {@link Batch} is single-use.
 */
@Component
class PostingService {

    private final JdbcClient jdbc;
    private final AppClock clock;
    private final AuditLog audit;

    PostingService(JdbcClient jdbc, AppClock clock, AuditLog audit) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.audit = audit;
    }

    // ------------------------------------------------------------------ shapes

    /** The header of a journal to write. */
    record Header(UUID entityId, JournalKind kind, String sourceModule, String sourceType, UUID sourceId,
            UUID businessEventId, Integer generation, UUID rulesetId, Integer rulesetVersion, String ruleId,
            String description, LocalDate documentDate, boolean opening, UUID postedBy) {

        Header {
            Objects.requireNonNull(entityId, "entityId");
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(sourceModule, "sourceModule");
            Objects.requireNonNull(sourceType, "sourceType");
            Objects.requireNonNull(description, "description");
            Objects.requireNonNull(documentDate, "documentDate");
        }
    }

    /** A written (or about to be written) posting line. */
    record PreparedLine(UUID id, int lineNo, Chart.Account account, String currency, long txnAmount,
            long functionalAmount, UUID fxRateId, String openItemKey, UUID partyId, LineKind kind, String taxCode,
            String memo, String taxRole, String taxKey) {
    }

    /** A journal ready to insert. */
    record PreparedJournal(UUID id, UUID tenantId, Header header, Period period, boolean late, UUID originalPeriodId,
            UUID reversesJournalId, List<PreparedLine> lines) {
    }

    /** A line after account resolution and conversion, before the open-item walk. */
    record ResolvedLine(Chart.Account account, String currency, long txnAmount, long functionalAmount, UUID fxRateId,
            String openItemKey, Chart.Account overflowAccount, String overflowKey, LocalDate itemOpenedOn,
            UUID partyId, LineKind kind, String taxCode, String memo, String taxRole, String taxKey, boolean carrying) {

        ResolvedLine(Chart.Account account, String currency, long txnAmount, long functionalAmount, UUID fxRateId,
                String openItemKey, Chart.Account overflowAccount, String overflowKey, LocalDate itemOpenedOn,
                UUID partyId, LineKind kind, String taxCode, String memo) {
            this(account, currency, txnAmount, functionalAmount, fxRateId, openItemKey, overflowAccount, overflowKey,
                    itemOpenedOn, partyId, kind, taxCode, memo, null, null, false);
        }

        ResolvedLine withFunctional(long functional, UUID rateId) {
            return new ResolvedLine(account, currency, txnAmount, functional, rateId, openItemKey, overflowAccount,
                    overflowKey, itemOpenedOn, partyId, kind, taxCode, memo, taxRole, taxKey, false);
        }

        boolean hasOverflow() {
            return overflowAccount != null;
        }
    }

    /** One journal of a batch: resolved on add, walked on {@link Batch#prepare}. */
    static final class Item {

        private final Header header;
        private PeriodRouter.Route route;
        private List<ResolvedLine> lines;
        private UUID reversesJournalId;
        private String reversalTargetEventKey;
        private PostingException failure;
        private PreparedJournal journal;

        private Item(Header header) {
            this.header = header;
        }

        Header header() {
            return header;
        }

        Optional<PostingException> failure() {
            return Optional.ofNullable(failure);
        }

        Optional<PreparedJournal> journal() {
            return Optional.ofNullable(journal);
        }
    }

    /** Per-entity caches of a batch. */
    private final class EntityBooks {

        final UUID entityId;
        final String functionalCurrency;
        final Chart chart;
        final PeriodRouter router;

        EntityBooks(UUID entityId) {
            this.entityId = entityId;
            this.functionalCurrency = jdbc.sql("select functional_currency from legal_entity where id = :id")
                    .param("id", entityId).query(String.class).single();
            this.chart = Chart.load(jdbc, entityId);
            this.router = new PeriodRouter(loadPeriods(entityId), month -> createPeriod(entityId, month));
        }
    }

    /** A unit of journals written together. */
    final class Batch {

        private final UUID tenantId;
        private final Instant now = clock.instant();
        private final Map<UUID, EntityBooks> books = new HashMap<>();
        private final List<Item> items = new ArrayList<>();
        private final OpenItemBook openItems = new OpenItemBook();
        private final FxConverter fx;
        private final Map<String, Item> byEventKey = new HashMap<>();
        private final Map<OpenItemBook.ItemKey, Long> storedOriginal = new HashMap<>();
        private boolean prepared;

        private Batch(UUID tenantId) {
            this.tenantId = tenantId;
            this.fx = new FxConverter(jdbc, tenantId);
        }

        List<Item> items() {
            return List.copyOf(items);
        }

        String functionalCurrency(UUID entityId) {
            return books(entityId).functionalCurrency;
        }

        /** Adds a journal from rule lines; resolution failures are recorded on the item. */
        Item add(Header header, List<JournalComposer.LineDraft> drafts, String eventKey) {
            Item item = new Item(header);
            items.add(item);
            try {
                EntityBooks b = books(header.entityId());
                item.route = header.opening() ? b.router.routeOpening()
                        : header.kind() == JournalKind.ADJUSTMENT ? b.router.routeAdjustment(header.documentDate())
                        : b.router.route(header.documentDate());
                item.lines = resolve(b, header, drafts);
                if (eventKey != null) {
                    byEventKey.put(eventKey, item);
                }
            } catch (PostingException e) {
                item.failure = e;
            }
            return item;
        }

        /**
         * Adds the reversal of the live journal of the event {@code targetEventKey} (BankMatchReversed): the target is
         * a journal of this batch or a stored one.
         */
        Item addReversalOfEvent(Header header, String targetEventKey) {
            Item item = new Item(header);
            items.add(item);
            try {
                EntityBooks b = books(header.entityId());
                item.route = b.router.route(header.documentDate());
                Item inBatch = byEventKey.get(targetEventKey);
                if (inBatch != null) {
                    if (inBatch.failure != null) {
                        throw new PostingException("reversal_target_missing",
                                "the event " + targetEventKey + " failed and has no journal");
                    }
                    item.reversalTargetEventKey = targetEventKey;
                    item.lines = List.of();
                } else {
                    UUID target = liveJournalOfEvent(header.entityId(), targetEventKey);
                    item.reversesJournalId = target;
                    item.lines = reversedLines(b, target);
                }
            } catch (PostingException e) {
                item.failure = e;
            }
            return item;
        }

        /** Adds the reversal of a stored journal (repost, R2b; the model test). */
        Item addReversal(Header header, UUID targetJournalId) {
            Item item = new Item(header);
            items.add(item);
            try {
                EntityBooks b = books(header.entityId());
                item.route = b.router.route(header.documentDate());
                item.reversesJournalId = targetJournalId;
                item.lines = reversedLines(b, targetJournalId);
            } catch (PostingException e) {
                item.failure = e;
            }
            return item;
        }

        /** Locks the open items the batch touches and walks every journal in order. */
        void prepare() {
            if (prepared) {
                throw new IllegalStateException("batch already prepared");
            }
            prepared = true;
            lockItems();
            for (Item item : items) {
                if (item.failure != null) {
                    continue;
                }
                OpenItemBook.Tx tx = openItems.begin();
                try {
                    List<ResolvedLine> lines = item.lines;
                    boolean reversal = item.header.kind() == JournalKind.REVERSAL;
                    if (item.reversalTargetEventKey != null) {
                        PreparedJournal target = byEventKey.get(item.reversalTargetEventKey).journal;
                        if (target == null) {
                            throw new PostingException("reversal_target_missing",
                                    "the event " + item.reversalTargetEventKey + " has no journal");
                        }
                        item.reversesJournalId = target.id();
                        lines = target.lines().stream().map(PostingService::negate).toList();
                    }
                    item.journal = walk(item, lines, reversal, tx);
                    tx.commit();
                } catch (PostingException e) {
                    item.failure = e;
                }
            }
        }

        /**
         * Inserts every prepared journal with its postings and the open-item deltas in one statement. Returns the
         * number of postings written.
         */
        int write() {
            if (!prepared) {
                prepare();
            }
            List<PreparedJournal> journals = items.stream().map(i -> i.journal).filter(Objects::nonNull).toList();
            if (journals.isEmpty()) {
                return 0;
            }
            return writeStatement(tenantId, now, journals, openItems.touched(), storedOriginal);
        }

        private EntityBooks books(UUID entityId) {
            EntityBooks b = books.get(entityId);
            if (b == null) {
                b = new EntityBooks(entityId);
                books.put(entityId, b);
            }
            return b;
        }

        private void lockItems() {
            Map<UUID, Set<OpenItemBook.ItemKey>> keys = new LinkedHashMap<>();
            for (Item item : items) {
                if (item.failure != null || item.lines == null) {
                    continue;
                }
                Set<OpenItemBook.ItemKey> set = keys.computeIfAbsent(item.header.entityId(),
                        k -> new LinkedHashSet<>());
                for (ResolvedLine line : item.lines) {
                    if (line.openItemKey() != null) {
                        set.add(new OpenItemBook.ItemKey(line.account().id(), line.openItemKey()));
                    }
                    if (line.overflowKey() != null) {
                        set.add(new OpenItemBook.ItemKey(line.overflowAccount().id(), line.overflowKey()));
                    }
                }
            }
            for (Map.Entry<UUID, Set<OpenItemBook.ItemKey>> e : keys.entrySet()) {
                if (e.getValue().isEmpty()) {
                    continue;
                }
                List<OpenItemBook.ItemKey> list = new ArrayList<>(e.getValue());
                String[] accounts = list.stream().map(k -> k.accountId().toString()).toArray(String[]::new);
                String[] itemKeys = list.stream().map(OpenItemBook.ItemKey::key).toArray(String[]::new);
                jdbc.sql("""
                                select o.account_id, o.item_key, o.side, o.currency, o.balance_minor,
                                       o.functional_balance_minor, o.party_id, o.original_minor
                                from ledger.open_item o
                                join unnest(cast(:accounts as uuid[]), cast(:keys as text[])) k(account_id, item_key)
                                  on o.account_id = k.account_id and o.item_key = k.item_key
                                where o.entity_id = :entity
                                order by o.account_id, o.item_key
                                for update of o
                                """)
                        .param("accounts", accounts)
                        .param("keys", itemKeys)
                        .param("entity", e.getKey())
                        .query(rs -> {
                            storedOriginal.put(new OpenItemBook.ItemKey(rs.getObject("account_id", UUID.class),
                                    rs.getString("item_key")), rs.getLong("original_minor"));
                            openItems.load(new OpenItemBook.ItemKey(rs.getObject("account_id", UUID.class),
                                            rs.getString("item_key")), Side.valueOf(rs.getString("side")),
                                    rs.getString("currency"), rs.getLong("balance_minor"),
                                    rs.getLong("functional_balance_minor"), rs.getObject("party_id", UUID.class));
                        });
            }
        }

        private PreparedJournal walk(Item item, List<ResolvedLine> lines, boolean reversal, OpenItemBook.Tx tx) {
            String failureCode = reversal ? "reversal_would_cross_zero" : "open_item_would_cross_zero";
            if (lines.stream().anyMatch(ResolvedLine::carrying)) {
                lines = carry(item, lines, tx);
            }
            List<PreparedLine> out = new ArrayList<>();
            LocalDate date = item.header.documentDate();
            for (ResolvedLine line : lines) {
                if (line.openItemKey() == null) {
                    out.add(prepared(out.size() + 1, line, line.account(), line.txnAmount(), line.functionalAmount(),
                            null));
                    continue;
                }
                OpenItemBook.ItemKey key = new OpenItemBook.ItemKey(line.account().id(), line.openItemKey());
                OpenItemBook.Split split = tx.split(key, line.txnAmount(), line.hasOverflow(),
                        line.account().normalSide(), failureCode);
                long keepFunctional = split.overflow() == 0 ? line.functionalAmount()
                        : FxConverter.proRata(line.functionalAmount(), split.keep(), line.txnAmount());
                if (split.keep() != 0 || (split.overflow() == 0 && keepFunctional != 0)) {
                    tx.move(key, line.currency(), split.keep(), keepFunctional, line.partyId(), date,
                            line.itemOpenedOn());
                    out.add(prepared(out.size() + 1, line, line.account(), split.keep(), keepFunctional,
                            line.openItemKey()));
                }
                if (split.overflow() != 0) {
                    long overflowFunctional = line.functionalAmount() - keepFunctional;
                    if (line.overflowKey() != null) {
                        OpenItemBook.ItemKey ok = new OpenItemBook.ItemKey(line.overflowAccount().id(),
                                line.overflowKey());
                        tx.split(ok, split.overflow(), false, line.overflowAccount().normalSide(), failureCode);
                        tx.move(ok, line.currency(), split.overflow(), overflowFunctional, line.partyId(), date, null);
                    }
                    out.add(prepared(out.size() + 1, line, line.overflowAccount(), split.overflow(),
                            overflowFunctional, line.overflowKey()));
                }
            }
            if (out.size() < 2) {
                throw new PostingException("unbalanced_draft", "a journal needs at least two lines");
            }
            return new PreparedJournal(Ids.newId(), tenantId, item.header, item.route.period(), item.route.late(),
                    item.route.originalPeriodId(), item.reversesJournalId, out);
        }

        private PreparedLine prepared(int lineNo, ResolvedLine line, Chart.Account account, long txn, long functional,
                String key) {
            return new PreparedLine(Ids.newId(), lineNo, account, line.currency(), txn, functional, line.fxRateId(), key,
                    line.partyId(), line.kind(), line.taxCode(), line.memo(), line.taxRole(), line.taxKey());
        }

        /**
         * Realized FX (r2a 2.9, D18): each CARRYING line takes the carrying functional amount of the open item it
         * settles (all of it when the line clears the item, else HALF_EVEN pro rata); the ledger then adds, per foreign
         * currency, the trading legs CURRENCY_EXCHANGE_{currency} (txn -T, functional -C) and
         * CURRENCY_EXCHANGE_{functional} (C), and one REALIZED_FX line for what is left (debit = loss). A currency
         * whose lines already sum to zero (a USD bill paid from a USD account) has no trade: its functional difference
         * goes to REALIZED_FX as a functional-only line of that currency.
         */
        private List<ResolvedLine> carry(Item item, List<ResolvedLine> lines, OpenItemBook.Tx tx) {
            EntityBooks b = books(item.header.entityId());
            String functionalCurrency = b.functionalCurrency;
            List<ResolvedLine> out = new ArrayList<>();
            Map<String, long[]> perCurrency = new LinkedHashMap<>();
            Set<String> carried = lines.stream().filter(ResolvedLine::carrying).map(ResolvedLine::currency)
                    .collect(java.util.stream.Collectors.toSet());
            for (ResolvedLine l : lines) {
                if (!l.carrying()) {
                    if (carried.contains(l.currency())) {
                        // a payment in the item's own currency: its bank side meets the item here, nothing is traded
                        long[] sums = perCurrency.computeIfAbsent(l.currency(), k -> new long[2]);
                        sums[0] = Math.addExact(sums[0], l.txnAmount());
                        sums[1] = Math.addExact(sums[1], l.functionalAmount());
                    }
                    out.add(l);
                    continue;
                }
                OpenItemBook.State s = tx.state(new OpenItemBook.ItemKey(l.account().id(), l.openItemKey()));
                long carrying;
                UUID rateId = null;
                if (s.balance() != 0 && l.currency().equals(s.currency())) {
                    carrying = l.txnAmount() == -s.balance() ? -s.functionalBalance()
                            : new BigDecimal(s.functionalBalance()).multiply(BigDecimal.valueOf(l.txnAmount()))
                                    .divide(BigDecimal.valueOf(s.balance()), 0, RoundingMode.HALF_EVEN)
                                    .longValueExact();
                } else {
                    FxConverter.Rate rate = fx.rate(l.currency(), functionalCurrency, item.header.documentDate());
                    carrying = FxConverter.convert(l.txnAmount(), l.currency(), functionalCurrency, rate.rate());
                    rateId = rate.id();
                }
                out.add(l.withFunctional(carrying, rateId));
                long[] sums = perCurrency.computeIfAbsent(l.currency(), k -> new long[2]);
                sums[0] = Math.addExact(sums[0], l.txnAmount());
                sums[1] = Math.addExact(sums[1], carrying);
            }
            for (Map.Entry<String, long[]> e : perCurrency.entrySet()) {
                long t = e.getValue()[0];
                long c = e.getValue()[1];
                if (t == 0) {
                    // the currency balances by itself: only its functional difference is realized
                    if (c != 0) {
                        out.add(new ResolvedLine(account(b, SystemAccounts.REALIZED_FX), e.getKey(), 0,
                                Math.negateExact(c), null, null, null, null, null, null, LineKind.REALIZED_FX, null,
                                "Realized FX"));
                    }
                    continue;
                }
                out.add(new ResolvedLine(account(b, SystemAccounts.currencyExchange(e.getKey())), e.getKey(),
                        Math.negateExact(t), Math.negateExact(c), null, null, null, null, null, null, LineKind.NORMAL,
                        null, "FX trading " + e.getKey()));
                out.add(new ResolvedLine(account(b, SystemAccounts.currencyExchange(functionalCurrency)),
                        functionalCurrency, c, c, null, null, null, null, null, null, LineKind.NORMAL, null,
                        "FX trading " + e.getKey()));
            }
            long residue = 0;
            for (ResolvedLine l : out) {
                residue = Math.addExact(residue, l.functionalAmount());
            }
            if (residue != 0) {
                out.add(new ResolvedLine(account(b, SystemAccounts.REALIZED_FX), functionalCurrency, -residue, -residue,
                        null, null, null, null, null, null, LineKind.NORMAL, null, "Realized FX"));
            }
            checkBalanced(out);
            return out;
        }

        private Chart.Account account(EntityBooks b, String systemKey) {
            Chart.Account a = b.chart.bySystemKey(systemKey);
            if (a == null) {
                throw new PostingException("account_not_found", "no account with system key " + systemKey);
            }
            return a;
        }

        private List<ResolvedLine> resolve(EntityBooks b, Header header, List<JournalComposer.LineDraft> drafts) {
            boolean reversal = header.kind() == JournalKind.REVERSAL;
            List<ResolvedLine> lines = new ArrayList<>();
            String firstForeign = null;
            long residue = 0;
            int converted = 0;
            // the difference of a carried currency is realized FX (carry), not conversion rounding
            Set<String> carried = drafts.stream()
                    .filter(d -> d.carrying() && d.currency() != null && !d.currency().equals(b.functionalCurrency))
                    .map(JournalComposer.LineDraft::currency).collect(java.util.stream.Collectors.toSet());
            for (JournalComposer.LineDraft d : drafts) {
                if (d.amountMinor() == 0 && d.kind() == LineKind.NORMAL
                        && (d.functionalAmountMinor() == null || d.functionalAmountMinor() == 0)) {
                    continue;
                }
                Chart.Account account = b.chart.resolve(d.account());
                String currency = d.currency() == null ? b.functionalCurrency : d.currency();
                validate(account, currency, d.openItemKey(), reversal,
                        d.kind() == LineKind.REVALUATION && d.openItemKey() == null ? "revaluation" : "line");
                Chart.Account overflowAccount = null;
                String overflowKey = null;
                if (d.overflow() != null) {
                    overflowAccount = b.chart.resolve(d.overflow().account());
                    overflowKey = d.overflow().openItemKey();
                    validate(overflowAccount, currency, overflowKey, reversal, "overflow");
                }
                long functional;
                UUID rateId = null;
                if (d.carrying() && !currency.equals(b.functionalCurrency)) {
                    lines.add(new ResolvedLine(account, currency, d.amountMinor(), 0, null, d.openItemKey(),
                            overflowAccount, overflowKey, d.itemOpenedOn(), d.partyId(), d.kind(), d.taxCode(),
                            d.memo(), d.taxRole(), d.taxKey(), true));
                    continue;
                }
                if (currency.equals(b.functionalCurrency)) {
                    if (d.functionalAmountMinor() != null && d.functionalAmountMinor() != d.amountMinor()) {
                        throw new PostingException("payload_invalid",
                                "a functional-currency line carries one amount, not " + d.amountMinor() + " and "
                                        + d.functionalAmountMinor());
                    }
                    if (d.kind() != LineKind.NORMAL && d.amountMinor() == 0) {
                        throw new PostingException("payload_invalid", d.kind() + " lines need a foreign currency");
                    }
                    functional = d.amountMinor();
                } else {
                    if (firstForeign == null && !carried.contains(currency)) {
                        firstForeign = currency;
                    }
                    if (d.functionalAmountMinor() != null) {
                        functional = d.functionalAmountMinor();
                    } else {
                        FxConverter.Rate rate = fx.rate(currency, b.functionalCurrency, header.documentDate());
                        functional = FxConverter.convert(d.amountMinor(), currency, b.functionalCurrency, rate.rate());
                        rateId = rate.id();
                        converted += carried.contains(currency) ? 0 : 1;
                    }
                }
                if (Long.signum(functional) * Long.signum(d.amountMinor()) < 0) {
                    throw new PostingException("payload_invalid", "transaction and functional amounts differ in sign");
                }
                lines.add(new ResolvedLine(account, currency, d.amountMinor(), functional, rateId, d.openItemKey(),
                        overflowAccount, overflowKey, d.itemOpenedOn(), d.partyId(), d.kind(), d.taxCode(), d.memo(),
                        d.taxRole(), d.taxKey(), false));
                residue = carried.contains(currency) ? residue : Math.addExact(residue, functional);
            }
            if (residue != 0 && firstForeign != null && converted > 0) {
                if (Math.abs(residue) > converted) {
                    throw new PostingException("fx_residue", "the converted journal is off by " + residue);
                }
                Chart.Account rounding = b.chart.bySystemKey(SystemAccounts.FX_ROUNDING);
                if (rounding == null) {
                    throw new PostingException("account_not_found", "no account with system key FX_ROUNDING");
                }
                lines.add(new ResolvedLine(rounding, firstForeign, 0, -residue, null, null, null, null, null, null,
                        LineKind.FX_ROUNDING, null, "FX rounding"));
            }
            if (lines.stream().noneMatch(ResolvedLine::carrying)) {
                checkBalanced(lines);
            }
            return lines;
        }

        private List<ResolvedLine> reversedLines(EntityBooks b, UUID targetJournalId) {
            List<ResolvedLine> lines = jdbc.sql("""
                            select p.account_id, p.txn_currency, p.txn_amount_minor, p.functional_amount_minor,
                                   p.fx_rate_id, p.open_item_key, p.party_id, p.line_kind, p.tax_code, p.memo,
                                   p.tax_role, p.tax_key
                            from ledger.posting p
                            where p.journal_id = :journal and p.entity_id = :entity
                            order by p.line_no
                            """)
                    .param("journal", targetJournalId)
                    .param("entity", b.entityId)
                    .query((rs, n) -> {
                        Chart.Account account = b.chart.byId(rs.getObject("account_id", UUID.class));
                        return new ResolvedLine(account, rs.getString("txn_currency"),
                                Math.negateExact(rs.getLong("txn_amount_minor")),
                                Math.negateExact(rs.getLong("functional_amount_minor")),
                                rs.getObject("fx_rate_id", UUID.class), rs.getString("open_item_key"), null, null, null,
                                rs.getObject("party_id", UUID.class), LineKind.valueOf(rs.getString("line_kind")),
                                rs.getString("tax_code"), rs.getString("memo"), rs.getString("tax_role"),
                                rs.getString("tax_key"), false);
                    })
                    .list();
            if (lines.isEmpty()) {
                throw new PostingException("reversal_target_missing", "journal " + targetJournalId + " has no lines");
            }
            return lines;
        }
    }

    // ------------------------------------------------------------------ entry points

    Batch batch(UUID tenantId) {
        return new Batch(tenantId);
    }

    /** The description of a reversal journal: {@code Reversal of {number or id}: {reason}}. */
    String reversalDescription(UUID targetJournalId, String reason) {
        String number = jdbc.sql("select number from ledger.journal where id = :id")
                .param("id", targetJournalId).query(String.class).optional().orElse(null);
        return "Reversal of " + (number != null ? number : targetJournalId) + ": " + reason;
    }

    // ------------------------------------------------------------------ helpers

    private static ResolvedLine negate(PreparedLine l) {
        return new ResolvedLine(l.account(), l.currency(), Math.negateExact(l.txnAmount()),
                Math.negateExact(l.functionalAmount()), l.fxRateId(), l.openItemKey(), null, null, null, l.partyId(),
                l.kind(), l.taxCode(), l.memo(), l.taxRole(), l.taxKey(), false);
    }

    static void validate(Chart.Account account, String currency, String key, boolean reversal, String what) {
        if (!account.postable()) {
            throw new PostingException("account_not_postable", "account " + account.code() + " is a header");
        }
        if (!account.active() && !reversal) {
            throw new PostingException("account_inactive", "account " + account.code() + " is inactive");
        }
        if (account.currency() != null && !account.currency().equals(currency)) {
            throw new PostingException("account_currency", "account " + account.code() + " takes only "
                    + account.currency() + ", not " + currency);
        }
        if (account.control() && key == null && !"revaluation".equals(what)) {
            throw new PostingException("open_item_key_required", "control account " + account.code()
                    + " needs an open-item key (" + what + ")");
        }
        if (!account.control() && key != null) {
            throw new PostingException("open_item_key_not_allowed", "account " + account.code()
                    + " takes no open-item key, got " + key);
        }
        if (key != null) {
            if (!OpenItemKeys.isValid(key)) {
                throw new PostingException("payload_invalid", "not an open-item key: " + key);
            }
            String expected;
            try {
                expected = OpenItemKeys.controlAccountOf(key);
            } catch (IllegalArgumentException unknownPrefix) {
                expected = null;
            }
            if (expected != null && account.systemKey() != null && !expected.equals(account.systemKey())) {
                throw new PostingException("open_item_key_account", "key " + key + " belongs on " + expected
                        + ", not " + account.systemKey());
            }
        }
    }

    static void checkBalanced(List<ResolvedLine> lines) {
        if (lines.size() < 2) {
            throw new PostingException("unbalanced_draft", "a journal needs at least two non-zero lines");
        }
        long functional = 0;
        Map<String, Long> perCurrency = new HashMap<>();
        for (ResolvedLine l : lines) {
            functional = Math.addExact(functional, l.functionalAmount());
            perCurrency.merge(l.currency(), l.txnAmount(), Math::addExact);
        }
        if (functional != 0) {
            throw new PostingException("unbalanced_draft", "the lines sum to " + functional
                    + " in the functional currency");
        }
        for (Map.Entry<String, Long> e : perCurrency.entrySet()) {
            if (e.getValue() != 0) {
                throw new PostingException("unbalanced_draft", "the " + e.getKey() + " lines sum to " + e.getValue());
            }
        }
    }

    private UUID liveJournalOfEvent(UUID entityId, String eventKey) {
        record Target(UUID eventId, String status, UUID journalId) {
        }
        Optional<Target> target = jdbc.sql("""
                        select e.id as event_id, e.status,
                               (select j.id from ledger.journal j
                                where j.business_event_id = e.id and j.kind <> 'REVERSAL'
                                  and not exists (select 1 from ledger.journal r where r.reverses_journal_id = j.id)
                                order by j.generation desc limit 1) as journal_id
                        from ledger.business_event e
                        where e.entity_id = :entity and e.event_key = :key
                        """)
                .param("entity", entityId)
                .param("key", eventKey)
                .query((rs, n) -> new Target(rs.getObject("event_id", UUID.class), rs.getString("status"),
                        rs.getObject("journal_id", UUID.class)))
                .optional();
        if (target.isEmpty() || !"POSTED".equals(target.get().status()) || target.get().journalId() == null) {
            throw new PostingException("reversal_target_missing", "no live journal of the event " + eventKey);
        }
        return target.get().journalId();
    }

    List<Period> loadPeriods(UUID entityId) {
        return jdbc.sql("""
                        select id, code, kind, status, start_date, end_date, fiscal_year
                        from ledger.fiscal_period where entity_id = :entity order by start_date
                        """)
                .param("entity", entityId)
                .query((rs, n) -> new Period(rs.getObject("id", UUID.class), rs.getString("code"),
                        PeriodKind.valueOf(rs.getString("kind")), PeriodStatus.valueOf(rs.getString("status")),
                        rs.getObject("start_date", LocalDate.class), rs.getObject("end_date", LocalDate.class),
                        rs.getInt("fiscal_year")))
                .list();
    }

    /** Creates the REGULAR period of {@code month} when missing (status OPEN, audited) and returns it. */
    Period createPeriod(UUID entityId, YearMonth month) {
        UUID tenantId = jdbc.sql("select tenant_id from legal_entity where id = :id").param("id", entityId)
                .query(UUID.class).single();
        UUID id = Ids.newId();
        int inserted = jdbc.sql("""
                        insert into ledger.fiscal_period (id, tenant_id, entity_id, code, kind, fiscal_year, start_date,
                                                          end_date, status, created_at)
                        values (:id, :tenantId, :entityId, :code, 'REGULAR', :year, :start, :end, 'OPEN', :createdAt)
                        on conflict (entity_id, code) do nothing
                        """)
                .param("id", id)
                .param("tenantId", tenantId)
                .param("entityId", entityId)
                .param("code", month.toString())
                .param("year", month.getYear())
                .param("start", month.atDay(1))
                .param("end", month.atEndOfMonth())
                .param("createdAt", OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC))
                .update();
        if (inserted > 0) {
            audit.recordForEntity(entityId, "ledger.period_created", "fiscal_period", id.toString(),
                    "Opened the period " + month, Map.of("code", month.toString(), "startDate",
                            month.atDay(1).toString(), "endDate", month.atEndOfMonth().toString()));
        }
        return loadPeriods(entityId).stream().filter(p -> p.code().equals(month.toString())).findFirst()
                .orElseThrow();
    }

    private int writeStatement(UUID tenantId, Instant now, List<PreparedJournal> journals,
            List<OpenItemBook.State> items, Map<OpenItemBook.ItemKey, Long> storedOriginal) {
        String createdAt = OffsetDateTime.ofInstant(now, ZoneOffset.UTC).toString();
        Columns j = new Columns();
        Columns p = new Columns();
        Columns o = new Columns();
        Map<UUID, UUID> entityOfAccount = new HashMap<>();
        for (PreparedJournal journal : journals) {
            Header h = journal.header();
            j.add("jId", journal.id()).add("jEntity", h.entityId()).add("jPeriod", journal.period().id())
                    .add("jDate", h.documentDate()).add("jLate", journal.late())
                    .add("jOriginal", journal.originalPeriodId()).add("jKind", h.kind().name())
                    .add("jModule", h.sourceModule()).add("jType", h.sourceType()).add("jSource", h.sourceId())
                    .add("jEvent", h.businessEventId()).add("jGeneration", h.generation())
                    .add("jReverses", journal.reversesJournalId()).add("jRuleset", h.rulesetId())
                    .add("jRulesetVersion", h.rulesetVersion()).add("jRule", h.ruleId())
                    .add("jDescription", h.description()).add("jPostedBy", h.postedBy());
            for (PreparedLine l : journal.lines()) {
                entityOfAccount.put(l.account().id(), h.entityId());
                p.add("pId", l.id()).add("pEntity", h.entityId()).add("pJournal", journal.id())
                        .add("pLine", l.lineNo()).add("pAccount", l.account().id()).add("pCurrency", l.currency())
                        .add("pTxn", l.txnAmount()).add("pFunctional", l.functionalAmount())
                        .add("pRate", l.fxRateId()).add("pKey", l.openItemKey()).add("pParty", l.partyId())
                        .add("pKind", l.kind().name()).add("pTax", l.taxCode()).add("pMemo", l.memo())
                        .add("pDate", h.documentDate()).add("pPeriod", journal.period().id())
                        .add("pTaxRole", l.taxRole()).add("pTaxKey", l.taxKey());
            }
        }
        for (OpenItemBook.State s : items) {
            // the candidate row carries the item's full new state (the rows are locked FOR UPDATE), so the CHECK
            // constraints PostgreSQL evaluates on it before the conflict test hold; posting_count stays a delta
            long original = storedOriginal.getOrDefault(s.id(), 0L) + s.deltaOriginal();
            o.add("oId", Ids.newId()).add("oEntity", entityOfAccount.get(s.id().accountId()))
                    .add("oAccount", s.id().accountId()).add("oKey", s.id().key()).add("oSide", s.side().name())
                    .add("oCurrency", s.currency()).add("oBalance", s.balance())
                    .add("oFunctional", s.functionalBalance()).add("oOriginal", original)
                    .add("oParty", s.partyId())
                    .add("oOpened", s.openedOn() != null ? s.openedOn() : s.lastMovementOn())
                    .add("oLast", s.lastMovementOn()).add("oClosed", s.balance() == 0 ? s.lastMovementOn() : null)
                    .add("oCount", s.deltaCount());
        }
        JdbcClient.StatementSpec statement = jdbc.sql(WRITE_SQL)
                .param("tenant", tenantId.toString())
                .param("createdAt", createdAt);
        statement = j.bind(statement, JOURNAL_COLUMNS);
        statement = p.bind(statement, POSTING_COLUMNS);
        statement = o.bind(statement, ITEM_COLUMNS);
        Map<String, Object> counts = statement.query().singleRow();
        return ((Number) counts.get("postings")).intValue();
    }

    private static final List<String> JOURNAL_COLUMNS = List.of("jId", "jEntity", "jPeriod", "jDate", "jLate",
            "jOriginal", "jKind", "jModule", "jType", "jSource", "jEvent", "jGeneration", "jReverses", "jRuleset",
            "jRulesetVersion", "jRule", "jDescription", "jPostedBy");
    private static final List<String> POSTING_COLUMNS = List.of("pId", "pEntity", "pJournal", "pLine", "pAccount",
            "pCurrency", "pTxn", "pFunctional", "pRate", "pKey", "pParty", "pKind", "pTax", "pMemo", "pDate",
            "pPeriod", "pTaxRole", "pTaxKey");
    private static final List<String> ITEM_COLUMNS = List.of("oId", "oEntity", "oAccount", "oKey", "oSide",
            "oCurrency", "oBalance", "oFunctional", "oOriginal", "oParty", "oOpened", "oLast", "oClosed", "oCount");

    /**
     * Column arrays bound as text arrays (cast to their SQL types in the statement), so the driver needs no type
     * mapping for uuid, date or boolean arrays.
     */
    private static final class Columns {

        private final Map<String, List<String>> values = new HashMap<>();

        Columns add(String column, Object value) {
            values.computeIfAbsent(column, k -> new ArrayList<>()).add(value == null ? null : value.toString());
            return this;
        }

        JdbcClient.StatementSpec bind(JdbcClient.StatementSpec spec, List<String> columns) {
            JdbcClient.StatementSpec out = spec;
            for (String column : columns) {
                out = out.param(column, values.getOrDefault(column, List.of()).toArray(String[]::new));
            }
            return out;
        }
    }

    /** The posting statement (docs/spec/ledger.md 9.8): journals, postings and sorted open-item upserts at once. */
    private static final String WRITE_SQL = """
            with j as (
                insert into ledger.journal (id, tenant_id, entity_id, period_id, document_date, late, original_period_id,
                                            kind, source_module, source_type, source_id, business_event_id, generation,
                                            reverses_journal_id, ruleset_id, ruleset_version, rule_id, description,
                                            posted_by, created_at)
                select u.id, cast(:tenant as uuid), u.entity_id, u.period_id, u.document_date, u.late,
                       u.original_period_id, u.kind, u.source_module, u.source_type, u.source_id, u.business_event_id,
                       u.generation, u.reverses_journal_id, u.ruleset_id, u.ruleset_version, u.rule_id, u.description,
                       u.posted_by, cast(:createdAt as timestamptz)
                from unnest(cast(:jId as uuid[]), cast(:jEntity as uuid[]), cast(:jPeriod as uuid[]),
                            cast(:jDate as date[]), cast(:jLate as boolean[]), cast(:jOriginal as uuid[]),
                            cast(:jKind as text[]), cast(:jModule as text[]), cast(:jType as text[]),
                            cast(:jSource as uuid[]), cast(:jEvent as uuid[]), cast(:jGeneration as int[]),
                            cast(:jReverses as uuid[]), cast(:jRuleset as uuid[]), cast(:jRulesetVersion as int[]),
                            cast(:jRule as text[]), cast(:jDescription as text[]), cast(:jPostedBy as uuid[]))
                     as u(id, entity_id, period_id, document_date, late, original_period_id, kind, source_module,
                          source_type, source_id, business_event_id, generation, reverses_journal_id, ruleset_id,
                          ruleset_version, rule_id, description, posted_by)
                returning id
            ), p as (
                insert into ledger.posting (id, tenant_id, entity_id, journal_id, line_no, account_id, txn_currency,
                                            txn_amount_minor, functional_amount_minor, fx_rate_id, open_item_key,
                                            party_id, line_kind, tax_code, memo, document_date, period_id, created_at,
                                            tax_role, tax_key)
                select u.id, cast(:tenant as uuid), u.entity_id, u.journal_id, u.line_no, u.account_id, u.txn_currency,
                       u.txn_amount_minor, u.functional_amount_minor, u.fx_rate_id, u.open_item_key, u.party_id,
                       u.line_kind, u.tax_code, u.memo, u.document_date, u.period_id, cast(:createdAt as timestamptz),
                       u.tax_role, u.tax_key
                from unnest(cast(:pId as uuid[]), cast(:pEntity as uuid[]), cast(:pJournal as uuid[]),
                            cast(:pLine as int[]), cast(:pAccount as uuid[]), cast(:pCurrency as text[]),
                            cast(:pTxn as bigint[]), cast(:pFunctional as bigint[]), cast(:pRate as uuid[]),
                            cast(:pKey as text[]), cast(:pParty as uuid[]), cast(:pKind as text[]),
                            cast(:pTax as text[]), cast(:pMemo as text[]), cast(:pDate as date[]),
                            cast(:pPeriod as uuid[]), cast(:pTaxRole as text[]), cast(:pTaxKey as text[]))
                     as u(id, entity_id, journal_id, line_no, account_id, txn_currency, txn_amount_minor,
                          functional_amount_minor, fx_rate_id, open_item_key, party_id, line_kind, tax_code, memo,
                          document_date, period_id, tax_role, tax_key)
                returning id
            ), o as (
                insert into ledger.open_item as oi (id, tenant_id, entity_id, account_id, item_key, side, currency,
                                                    balance_minor, functional_balance_minor, original_minor, party_id,
                                                    opened_on, last_movement_on, closed_on, posting_count, created_at)
                select d.id, cast(:tenant as uuid), d.entity_id, d.account_id, d.item_key, d.side, d.currency,
                       d.balance_minor, d.functional_balance_minor, d.original_minor, d.party_id, d.opened_on,
                       d.last_movement_on, d.closed_on, d.posting_count, cast(:createdAt as timestamptz)
                from unnest(cast(:oId as uuid[]), cast(:oEntity as uuid[]), cast(:oAccount as uuid[]),
                            cast(:oKey as text[]), cast(:oSide as text[]), cast(:oCurrency as text[]),
                            cast(:oBalance as bigint[]), cast(:oFunctional as bigint[]), cast(:oOriginal as bigint[]),
                            cast(:oParty as uuid[]), cast(:oOpened as date[]), cast(:oLast as date[]),
                            cast(:oClosed as date[]), cast(:oCount as int[]))
                     as d(id, entity_id, account_id, item_key, side, currency, balance_minor, functional_balance_minor,
                          original_minor, party_id, opened_on, last_movement_on, closed_on, posting_count)
                order by d.account_id, d.item_key
                on conflict (entity_id, account_id, item_key) do update set
                    balance_minor            = excluded.balance_minor,
                    functional_balance_minor = excluded.functional_balance_minor,
                    original_minor           = excluded.original_minor,
                    party_id                 = coalesce(oi.party_id, excluded.party_id),
                    last_movement_on         = greatest(oi.last_movement_on, excluded.last_movement_on),
                    closed_on                = case when excluded.balance_minor = 0
                                                    then greatest(oi.last_movement_on, excluded.last_movement_on) end,
                    posting_count            = oi.posting_count + excluded.posting_count,
                    version                  = oi.version + 1
                returning id
            )
            select (select count(*) from j) as journals, (select count(*) from p) as postings,
                   (select count(*) from o) as items
            """;
}
