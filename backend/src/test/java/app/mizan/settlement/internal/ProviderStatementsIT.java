package app.mizan.settlement.internal;

import static app.mizan.platform.tenancy.TestTenants.asSystem;
import static app.mizan.platform.tenancy.TestTenants.owner;
import static org.assertj.core.api.Assertions.assertThat;

import app.mizan.disputes.DisputesJobs;
import app.mizan.intake.IntakeJobs;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.tenancy.PlatformDataTest;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

/**
 * R2c gateway payouts (r2c 4.3, 5.4, 12.3): settlement lines per line kind, GATEWAY_FEE_MISMATCH and CHARGEBACK
 * drafts, the PayoutVerified event and its balance, the transitions, a revision held without posting, and
 * fn_estimate_fees in parity with the Java capture-fee audit.
 */
@PlatformDataTest
class ProviderStatementsIT {

    static final Instant AT = Instant.parse("2026-12-01T08:00:00Z");
    static final LocalDate DAY = LocalDate.of(2026, 11, 20);
    static final String TERMS = """
            {"currency": "EGP", "vatRateBp": 1400, "tolerance": {"minor": 0, "bp": 0},
             "captureFee": {"bp": 250, "flatMinor": 100}, "payout": {"cycle": "WEEKLY", "days": ["SUN"]}}
            """;

    @Autowired
    TransactionTemplate transactions;
    @Autowired
    ProcessStatementHandler handler;

    @Test
    void aGatewayPayoutRaisesItsFindingsPostsPayoutVerifiedAndARevisionIsHeld() {
        SettlementDb db = new SettlementDb();
        UUID kemet = provider(db, "KEMETPAY");
        UUID calendar = owner().sql("select calendar_id from legal_entity where id = :id").param("id", db.entity)
                .query(UUID.class).single();
        owner().sql("""
                        insert into settlement.provider_contract (id, tenant_id, entity_id, provider_party_id, kind,
                                                                  version, effective_from, currency, calendar_id, terms)
                        values (:id, :t, :e, :p, 'GATEWAY', 1, date '2026-11-01', 'EGP', :cal, cast(:terms as jsonb))
                        """)
                .param("id", Ids.newId()).param("t", db.tenant).param("e", db.entity).param("p", kemet)
                .param("cal", calendar).param("terms", TERMS).update();

        UUID st = statement(db, kemet, "KP-PO-1", 1, null);
        line(db, st, 1, "{\"lineType\": \"CAPTURE\", \"transactionRef\": \"TX1\", \"grossMinor\": 10000, "
                + "\"feeMinor\": 400, \"feeVatMinor\": 56}", 9544);
        line(db, st, 2, "{\"lineType\": \"CHARGEBACK\", \"transactionRef\": \"TX2\", \"caseRef\": \"CB1\", "
                + "\"grossMinor\": 5000}", -5000);
        line(db, st, 3, "{\"lineType\": \"CHARGEBACK_FEE\", \"caseRef\": \"CB1\", \"feeMinor\": 1500, "
                + "\"feeVatMinor\": 210}", -1710);
        asSystem(transactions, db.tenant, s -> handler.process(st));

        List<Map<String, Object>> rows = owner().sql("""
                        select line_kind, match_method, status, transaction_ref, case_ref, open_item_key,
                               charged_fees_minor, exception_types::text as types
                        from settlement.settlement_line where statement_id = :s order by line_no
                        """).param("s", st).query().listOfRows();
        assertThat(rows).extracting(r -> r.get("line_kind"))
                .containsExactly("CAPTURE", "CHARGEBACK", "CHARGEBACK_FEE");
        assertThat(rows).allSatisfy(r -> assertThat(r.get("status")).isEqualTo("POSTED"));
        assertThat(rows.get(0).get("open_item_key")).isEqualTo("PSPTX:KEMETPAY:TX1");
        assertThat(rows.get(1).get("open_item_key")).isEqualTo("CHARGEBACK:KEMETPAY:CB1");
        assertThat((String) rows.get(0).get("types")).contains("GATEWAY_FEE_MISMATCH");

        List<JsonNode> drafts = drafts(db);
        JsonNode fee = drafts.stream().filter(d -> d.get("type").asString().equals("GATEWAY_FEE_MISMATCH"))
                .findFirst().orElseThrow();
        assertThat(fee.get("evidenceKey").asString()).isEqualTo("GWFEE:KEMETPAY:TX1");
        assertThat(fee.get("exposureMinor").asLong()).isEqualTo(57); // 400 - 350, plus 14% VAT
        JsonNode chargeback = drafts.stream().filter(d -> d.get("type").asString().equals("CHARGEBACK"))
                .findFirst().orElseThrow();
        assertThat(chargeback.get("evidenceKey").asString()).isEqualTo("CHARGEBACK:KEMETPAY:CB1");
        assertThat(chargeback.get("exposureMinor").asLong()).isEqualTo(6710);

        JsonNode event = SettlementDbEvents.payload(db.tenant, "PayoutVerified:" + st);
        assertThat(event.get("netMinor").asLong()).isEqualTo(10000 - 400 - 56 - 5000 - 1500 - 210);
        assertThat(event.get("payoutRef").asString()).isEqualTo("KP-PO-1");
        assertThat(transitions(db, st)).containsExactly("PUBLISHED->MATCHED", "MATCHED->POSTED");

        // a revision posts nothing (r2c 4.6)
        UUID rev = statement(db, kemet, "KP-PO-1", 2, st);
        line(db, rev, 1, "{\"lineType\": \"CAPTURE\", \"transactionRef\": \"TX9\", \"grossMinor\": 1000, "
                + "\"feeMinor\": 125, \"feeVatMinor\": 18}", 857);
        asSystem(transactions, db.tenant, s -> handler.process(rev));
        assertThat(owner().sql("select distinct status from settlement.settlement_line where statement_id = :s")
                .param("s", rev).query(String.class).list()).containsExactly("HELD");
        assertThat(owner().sql("select count(*) from ledger.business_event where tenant_id = :t and event_key = :k")
                .param("t", db.tenant).param("k", "PayoutVerified:" + rev).query(Long.class).single()).isZero();

        // parity: the SQL estimate charges what the Java audit expected
        List<Map<String, Object>> estimate = owner().sql("""
                        select fee_type, net_minor, vat_minor
                        from settlement.fn_estimate_fees(:e, :p, null, null, null, null, 10000, 'CAPTURE', :d)
                        """).param("e", db.entity).param("p", kemet).param("d", DAY).query().listOfRows();
        assertThat(estimate).hasSize(1);
        assertThat(((Number) estimate.getFirst().get("net_minor")).longValue()).isEqualTo(350);
        assertThat(((Number) estimate.getFirst().get("vat_minor")).longValue()).isEqualTo(49);
    }

    static UUID provider(SettlementDb db, String code) {
        UUID id = Ids.newId();
        owner().sql("""
                        insert into party (id, tenant_id, kind, code, name_en, name_ar)
                        values (:id, :t, 'PROVIDER', :code, :code, :code)
                        """).param("id", id).param("t", db.tenant).param("code", code).update();
        db.parties.put(code, id);
        return id;
    }

    static UUID statement(SettlementDb db, UUID provider, String ref, int revision, UUID supersedes) {
        byte[] content = (ref + "#" + UUID.randomUUID()).getBytes(StandardCharsets.UTF_8);
        byte[] sha = SettlementDb.sha256(content);
        owner().sql("insert into document_blob (sha256, bytes, size_bytes) values (:sha, :bytes, :size) "
                        + "on conflict do nothing")
                .param("sha", sha).param("bytes", content).param("size", content.length).update();
        UUID document = Ids.newId();
        owner().sql("""
                        insert into document (id, tenant_id, entity_id, kind, subject_type, file_name, content_type,
                                              size_bytes, sha256, created_by)
                        values (:id, :t, :e, 'UPLOAD', 'intake.import_file', :name, 'text/csv', :size, :sha, :user)
                        """)
                .param("id", document).param("t", db.tenant).param("e", db.entity).param("name", ref + ".csv")
                .param("size", content.length).param("sha", sha).param("user", db.uploader).update();
        UUID file = Ids.newId();
        owner().sql("""
                        insert into intake.import_file (id, tenant_id, entity_id, file_name, content_type, size_bytes,
                            sha256, document_id, format, kind, counterparty_party_id, state, uploaded_by, uploaded_at,
                            state_changed_at)
                        values (:id, :t, :e, :name, 'text/csv', :size, :sha, :document, 'CSV', 'PAYOUT',
                                :provider, 'UPLOADED', :user, :at, :at)
                        """)
                .param("id", file).param("t", db.tenant).param("e", db.entity).param("name", ref + ".csv")
                .param("size", content.length).param("sha", sha).param("document", document)
                .param("provider", provider).param("user", db.uploader).param("at", Timestamp.from(AT)).update();
        UUID id = Ids.newId();
        owner().sql("""
                        insert into intake.statement (id, tenant_id, entity_id, import_file_id, kind,
                            counterparty_party_id, statement_ref, statement_key, period_start, period_end,
                            statement_date, revision, supersedes_statement_id, state, oracle_method, currency, computed_net_minor, line_count,
                            lines_hash, published_at, state_changed_at, created_at)
                        values (:id, :t, :e, :file, 'PAYOUT', :provider, :ref, :key, :from, :to, :to, :revision,
                                :supersedes, 'PUBLISHED', 'SUMMARY_TOTALS', 'EGP', 0, 0, :hash, :at, :at, :at)
                        """)
                .param("id", id).param("t", db.tenant).param("e", db.entity).param("file", file)
                .param("provider", provider).param("ref", ref).param("key", "KEMETPAY:" + ref)
                .param("from", DAY.minusDays(6)).param("to", DAY).param("revision", revision)
                .param("supersedes", supersedes)
                .param("hash", HexFormat.of().formatHex(SettlementDb.sha256(id.toString()
                        .getBytes(StandardCharsets.UTF_8))))
                .param("at", Timestamp.from(AT)).update();
        return id;
    }

    static void line(SettlementDb db, UUID statement, int lineNo, String payload, long amount) {
        owner().sql("""
                        insert into intake.statement_line (id, tenant_id, entity_id, statement_id, line_no, line_type,
                            line_key, line_hash, txn_date, amount_minor, currency, payload, created_at)
                        values (:id, :t, :e, :statement, :no, :type, :key, :hash, :date, :amount, 'EGP',
                                cast(:payload as jsonb), :at)
                        """)
                .param("id", Ids.newId()).param("t", db.tenant).param("e", db.entity).param("statement", statement)
                .param("no", lineNo).param("type", amount < 0 ? "DEBIT" : "CREDIT").param("key", "L" + lineNo)
                .param("hash", HexFormat.of().formatHex(SettlementDb.sha256((statement + "|" + lineNo)
                        .getBytes(StandardCharsets.UTF_8))))
                .param("date", DAY).param("amount", amount).param("payload", payload)
                .param("at", Timestamp.from(AT)).update();
    }

    static List<JsonNode> drafts(SettlementDb db) {
        List<JsonNode> drafts = new ArrayList<>();
        for (Map<String, Object> job : db.jobs(DisputesJobs.RAISE_EXCEPTIONS)) {
            WorldFixture.JSON.readTree((String) job.get("payload")).get("drafts").forEach(drafts::add);
        }
        return drafts;
    }

    static List<String> transitions(SettlementDb db, UUID statement) {
        List<String> out = new ArrayList<>();
        for (Map<String, Object> job : db.jobs(IntakeJobs.TRANSITION_STATEMENT)) {
            JsonNode payload = WorldFixture.JSON.readTree((String) job.get("payload"));
            if (payload.get("statementId").asString().equals(statement.toString())) {
                out.add(payload.get("from").asString() + "->" + payload.get("to").asString());
            }
        }
        return out;
    }

    /** Reads a submitted business event's payload. */
    static final class SettlementDbEvents {
        static JsonNode payload(UUID tenant, String key) {
            return WorldFixture.JSON.readTree(owner().sql("""
                            select payload::text from ledger.business_event where tenant_id = :t and event_key = :key
                            """).param("t", tenant).param("key", key).query(String.class).single());
        }
    }
}
