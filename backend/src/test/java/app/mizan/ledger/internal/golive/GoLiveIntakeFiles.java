package app.mizan.ledger.internal.golive;

import static app.mizan.platform.tenancy.TestTenants.owner;

import app.mizan.ledger.TestBooks;
import app.mizan.platform.ids.Ids;
import app.mizan.seed.generator.GeneratedWorld;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import tools.jackson.databind.json.JsonMapper;

/**
 * Writes the generator's go-live files as published intake statements (the rows intake's publish step leaves:
 * {@code intake.import_file}, {@code intake.statement}, {@code intake.statement_line} in the canonical go-live shape of
 * docs/spec/ledger.md 11.1), so the ledger's go-live reads exactly what it reads in production. The import file stays
 * UPLOADED (no template rows are needed; the ledger reads only its name and document).
 */
final class GoLiveIntakeFiles {

    static final JsonMapper JSON = JsonMapper.builder().build();

    private final TestBooks books;
    private final UUID uploader;

    GoLiveIntakeFiles(TestBooks books, UUID uploader) {
        this.books = books;
        this.uploader = uploader;
    }

    /** A line of a go-live statement. */
    record Line(String type, String key, long amount, LocalDate txnDate, String reference, String awb,
            Map<String, Object> payload) {
    }

    static List<Line> trialBalance(GeneratedWorld.GoLive g) {
        List<Line> out = new ArrayList<>();
        for (GeneratedWorld.TbLine l : g.trialBalance()) {
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("accountCode", l.accountCode());
            p.put("accountName", l.accountName());
            p.put("debitMinor", l.debitMinor());
            p.put("creditMinor", l.creditMinor());
            out.add(new Line("TB", "TB:" + l.accountCode(), l.debitMinor() - l.creditMinor(), null, null, null, p));
        }
        return out;
    }

    static List<Line> items(GeneratedWorld.GoLive g) {
        List<Line> out = new ArrayList<>();
        for (GeneratedWorld.PendingCodItem i : g.pendingCod()) {
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("itemType", "PENDING_COD");
            p.put("accountCode", i.accountCode());
            p.put("providerCode", i.providerCode());
            p.put("awb", i.awb());
            p.put("orderNumber", i.orderRef());
            p.put("itemDate", i.deliveredOn().toString());
            p.put("currency", "EGP");
            p.put("amountMinor", i.codMinor());
            p.put("openItemKey", i.openItemKey());
            out.add(new Line("PENDING_COD", i.openItemKey(), i.codMinor(), i.deliveredOn(), i.orderRef(), i.awb(), p));
        }
        for (GeneratedWorld.RemittanceInTransitItem r : g.remittancesInTransit()) {
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("itemType", "REMITTANCE_IN_TRANSIT");
            p.put("accountCode", r.accountCode());
            p.put("providerCode", r.providerCode());
            p.put("statementRef", r.statementRef());
            p.put("periodStart", r.periodStart().toString());
            p.put("periodEnd", r.periodEnd().toString());
            p.put("itemDate", r.statementDate().toString());
            p.put("currency", "EGP");
            p.put("amountMinor", r.netMinor());
            p.put("openItemKey", r.openItemKey());
            out.add(new Line("REMITTANCE_IN_TRANSIT", r.openItemKey(), r.netMinor(), r.statementDate(),
                    r.statementRef(), null, p));
        }
        for (GeneratedWorld.BankBalanceItem b : g.bankBalances()) {
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("itemType", "BANK_BALANCE");
            p.put("accountCode", b.accountCode());
            p.put("moneyAccountCode", b.moneyAccountCode());
            p.put("bankName", b.bankName());
            p.put("itemDate", b.balanceDate().toString());
            p.put("currency", "EGP");
            p.put("amountMinor", b.balanceMinor());
            out.add(new Line("BANK_BALANCE", "BANK:" + b.moneyAccountCode(), b.balanceMinor(), b.balanceDate(),
                    b.moneyAccountCode(), null, p));
        }
        return out;
    }

    /** Publishes a statement of {@code kind}; a revision above 1 supersedes {@code previous}. Returns its id. */
    UUID publish(String kind, int revision, UUID previous, List<Line> lines) {
        UUID document = Ids.newId();
        byte[] bytes = (kind + revision + document).getBytes(StandardCharsets.UTF_8);
        byte[] sha = sha(bytes);
        owner().sql("""
                        insert into document_blob (sha256, bytes, size_bytes) values (:sha, :bytes, :size)
                        on conflict do nothing
                        """).param("sha", sha).param("bytes", bytes).param("size", bytes.length).update();
        String fileName = kind.equals("OPENING_TB") ? "opening-tb.csv" : "opening-items.csv";
        owner().sql("""
                        insert into document (id, tenant_id, entity_id, kind, file_name, content_type, size_bytes,
                                              sha256)
                        values (:id, :t, :e, 'UPLOAD', :name, 'text/csv', :size, :sha)
                        """).param("id", document).param("t", books.tenant()).param("e", books.entity())
                .param("name", fileName).param("size", bytes.length).param("sha", sha).update();
        UUID file = Ids.newId();
        owner().sql("""
                        insert into intake.import_file (id, tenant_id, entity_id, file_name, content_type, size_bytes,
                                                        sha256, document_id, format, kind, state, uploaded_by,
                                                        uploaded_at, state_changed_at)
                        values (:id, :t, :e, :name, 'text/csv', :size, :sha, :doc, 'CSV', :kind, 'UPLOADED', :user,
                                now(), now())
                        """).param("id", file).param("t", books.tenant()).param("e", books.entity())
                .param("name", fileName).param("size", bytes.length).param("sha", sha).param("doc", document)
                .param("kind", kind).param("user", uploader).update();
        if (previous != null) {
            owner().sql("update intake.statement set state = 'SUPERSEDED' where id = :id").param("id", previous)
                    .update();
        }
        UUID statement = Ids.newId();
        long net = lines.stream().mapToLong(Line::amount).sum();
        owner().sql("""
                        insert into intake.statement (id, tenant_id, entity_id, import_file_id, kind, statement_ref,
                                                      statement_key, period_start, period_end, statement_date, revision,
                                                      supersedes_statement_id, state, oracle_method, currency,
                                                      computed_net_minor, line_count, lines_hash, published_at,
                                                      state_changed_at, created_at)
                        values (:id, :t, :e, :file, :kind, :ref, :key, :start, :end, :end, :revision, :previous,
                                'PUBLISHED', 'GOLIVE_TIE_OUT', 'EGP', :net, :count, :hash, now(), now(), now())
                        """).param("id", statement).param("t", books.tenant()).param("e", books.entity())
                .param("file", file).param("kind", kind).param("ref", kind + "-EG01")
                .param("key", kind + ":EG01").param("start", LocalDate.of(2026, 10, 1))
                .param("end", TestBooks.OPENING_END).param("revision", revision).param("previous", previous)
                .param("net", net).param("count", lines.size())
                .param("hash", HexFormat.of().formatHex(sha((kind + revision + net).getBytes(StandardCharsets.UTF_8))))
                .update();
        int n = 0;
        for (Line l : lines) {
            n++;
            owner().sql("""
                            insert into intake.statement_line (id, tenant_id, entity_id, statement_id, line_no, line_type,
                                                               line_key, line_hash, txn_date, reference,
                                                               reference_normalized, awb, awb_normalized, amount_minor,
                                                               currency, payload, created_at)
                            values (:id, :t, :e, :s, :n, :type, :key, :hash, :date, :ref, :ref, :awb, :awb, :amount,
                                    'EGP', cast(:payload as jsonb), now())
                            """).param("id", Ids.newId()).param("t", books.tenant()).param("e", books.entity())
                    .param("s", statement).param("n", n).param("type", l.type()).param("key", l.key())
                    .param("hash", HexFormat.of().formatHex(sha((l.key() + l.amount()).getBytes(StandardCharsets.UTF_8))))
                    .param("date", l.txnDate()).param("ref", l.reference()).param("awb", l.awb())
                    .param("amount", l.amount()).param("payload", JSON.writeValueAsString(l.payload()))
                    .update();
        }
        return statement;
    }

    /** The job payload intake enqueues on publish ({@code intake.StatementPublished}). */
    Map<String, Object> published(UUID statement, String kind, int revision, UUID previous) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("statementId", statement.toString());
        m.put("entityId", books.entity().toString());
        m.put("kind", kind);
        m.put("counterpartyId", null);
        m.put("revision", revision);
        m.put("supersedesStatementId", previous == null ? null : previous.toString());
        return m;
    }

    private static byte[] sha(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
