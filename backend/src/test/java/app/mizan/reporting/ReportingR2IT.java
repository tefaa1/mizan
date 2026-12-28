package app.mizan.reporting;

import static app.mizan.platform.tenancy.TestTenants.session;
import static app.mizan.platform.tenancy.TestTenants.xsrf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import app.mizan.platform.ids.Ids;
import app.mizan.platform.tenancy.PlatformDataTest;
import app.mizan.reporting.ReportingFixture.Line;
import app.mizan.reporting.internal.DailyFlashes;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reporting R2 (lane REP): financial statements, provider reports (scorecard, leakage, balance tie-out), the Zoho
 * Books export with FULL scope and closed-period reuse, the daily flash and its outbox e-mail. Upstream rows are
 * inserted by SQL as the database owner (SPEC 4.1).
 */
@PlatformDataTest
class ReportingR2IT {

    static final Instant AT = Instant.parse("2026-11-20T10:00:00Z");

    @Autowired
    MockMvc mvc;

    @Autowired
    JsonMapper json;

    @Autowired
    DailyFlashes flashes;

    static final Map<String, String> LINES = Map.ofEntries(Map.entry("1110", "BS.CA.CASH"),
            Map.entry("1120", "BS.CA.CASH"), Map.entry("1200", "BS.CA.COURIER"), Map.entry("1210", "BS.CA.COURIER"),
            Map.entry("1410", "BS.CA.TAX"), Map.entry("2100", "BS.CL.PAYABLES"), Map.entry("3900", "BS.EQ.CLEARING"),
            Map.entry("4100", "PL.REV.SALES"), Map.entry("5210", "PL.OPEX.FULFILMENT"),
            Map.entry("5220", "PL.OPEX.BANK"), Map.entry("6900", "PL.OPEX.LOSSES"));

    JsonNode getJson(ReportingFixture f, String path, String... params) throws Exception {
        MockHttpServletRequestBuilder request = get(path)
                .with(session(f.tenant, f.user, List.of(f.entity), "reports:read", "exports:run"));
        for (int i = 0; i < params.length; i += 2) {
            request = request.param(params[i], params[i + 1]);
        }
        return json.readTree(mvc.perform(request).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString(StandardCharsets.UTF_8));
    }

    static void books(ReportingFixture f) {
        LINES.forEach((code, line) -> f.owner.sql("update ledger.account set report_line = :l where id = :id")
                .param("l", line).param("id", f.accounts.get(code)).update());
        f.owner.sql("update legal_entity set mode = 'BOOKS' where id = :e").param("e", f.entity).update();
    }

    // --- financial statements -----------------------------------------------------------------------------------------

    @Test
    void financialStatementsTieTogether() throws Exception {
        ReportingFixture f = ReportingFixture.build();
        // FINANCE_OPS: not available
        mvc.perform(get("/api/reports/financial-statements").param("statement", "PL")
                        .with(session(f.tenant, f.user, List.of(f.entity), "reports:read")))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("books_mode_required"));
        books(f);
        UUID nov = f.periods.get("2026-11");
        mvc.perform(get("/api/reports/financial-statements")
                        .with(session(f.tenant, f.user, List.of(f.entity), "reports:read")))
                .andExpect(status().is(422));

        JsonNode pl = getJson(f, "/api/reports/financial-statements", "statement", "PL", "fromPeriodId",
                nov.toString(), "toPeriodId", nov.toString(), "compare", "PRIOR_PERIOD", "lang", "ar");
        long expected = -f.owner.sql("""
                        select coalesce(sum(p.functional_amount_minor), 0) from ledger.posting p
                        join ledger.account a on a.id = p.account_id
                        where p.entity_id = :e and p.period_id = :p and a.type in ('INCOME', 'EXPENSE')
                        """).param("e", f.entity).param("p", nov).query(Long.class).single();
        assertThat(pl.get("totals").get("netIncome").get("current").asLong()).isEqualTo(expected);
        assertThat(pl.get("lang").asString()).isEqualTo("ar");
        assertThat(pl.get("columns")).hasSize(1); // no regular period before November
        assertThat(pl.get("unmappedAccounts").toString()).contains("\"2900\"");

        JsonNode bs = getJson(f, "/api/reports/financial-statements", "statement", "BS", "periodId", nov.toString());
        assertThat(bs.get("balanced").asBoolean()).isTrue();
        assertThat(bs.get("totals").get("assets").get("current").asLong()).isPositive();
        long earnings = 0;
        for (JsonNode section : bs.get("sections")) {
            for (JsonNode line : section.get("lines")) {
                if (line.get("code").asString().equals("BS.EQ.CURRENT_EARNINGS")) {
                    earnings = line.get("amounts").get("current").asLong();
                }
            }
        }
        assertThat(earnings).isEqualTo(expected);
        assertThat(bs.get("openingBalanceClearingMinor").asLong()).isNotZero(); // the fixture's go-live is partial

        JsonNode cf = getJson(f, "/api/reports/financial-statements", "statement", "CF", "fromPeriodId",
                nov.toString(), "toPeriodId", nov.toString());
        assertThat(cf.get("unreconciledMinor").asLong()).isZero();
    }

    // --- provider reports ---------------------------------------------------------------------------------------------

    UUID order(ReportingFixture f, String number) {
        UUID order = Ids.newId();
        f.owner.sql("""
                        insert into commerce.sales_order (id, tenant_id, entity_id, source, channel, external_id,
                            order_number, ordered_at, ordered_on, payment_method, status, reference_only, currency,
                            subtotal_minor, discount_minor, shipping_gross_minor, shipping_vat_minor,
                            shipping_tax_code, tax_minor, total_minor, customer_label, ship_governorate,
                            ship_city, source_updated_at, created_at, updated_at)
                        values (:id, :t, :e, 'WEBHOOK', 'SHOPIFY', :ext, :number, :at, :on, 'COD', 'DELIVERED', false,
                                'EGP', 1000, 0, 0, 0, 'EG-VAT-14', 0, 1000, 'X', 'Cairo', 'Nasr City', :at, :at, :at)
                        """)
                .param("id", order).param("t", f.tenant).param("e", f.entity).param("ext", "ext-" + number)
                .param("number", number).param("at", Timestamp.from(AT)).param("on", LocalDate.of(2026, 11, 20))
                .update();
        return order;
    }

    void shipment(ReportingFixture f, UUID order, String awb, UUID provider, long cod) {
        f.owner.sql("""
                        insert into commerce.shipment (id, tenant_id, entity_id, order_id, awb, kind, status,
                            provider_party_id, carrier_party_id, currency, initial_cod_minor, final_cod_minor,
                            cod_due_minor, last_sequence, ofd_sequence, final_sequence, picked_up_on,
                            out_for_delivery_on, delivered_on, last_event_at, last_event_on, reference_only,
                            created_at, updated_at)
                        values (:id, :t, :e, :order, :awb, 'FORWARD', 'DELIVERED', :p, :p, 'EGP', :cod, :cod, :cod,
                                2, 1, 2, date '2026-11-20', date '2026-11-21', date '2026-11-21', :at,
                                date '2026-11-21', false, :at, :at)
                        """)
                .param("id", Ids.newId()).param("t", f.tenant).param("e", f.entity).param("order", order)
                .param("awb", awb).param("p", provider).param("cod", cod).param("at", Timestamp.from(AT)).update();
    }

    UUID balanceReport(ReportingFixture f, UUID provider, Map<String, Long> lines) {
        byte[] content = ("balance:" + Ids.newId()).getBytes(StandardCharsets.UTF_8);
        byte[] sha;
        try {
            sha = java.security.MessageDigest.getInstance("SHA-256").digest(content);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        f.owner.sql("insert into document_blob (sha256, bytes, size_bytes) values (:sha, :b, :s) on conflict do nothing")
                .param("sha", sha).param("b", content).param("s", content.length).update();
        UUID document = Ids.newId();
        f.owner.sql("""
                        insert into document (id, tenant_id, entity_id, kind, subject_type, file_name, content_type,
                                              size_bytes, sha256, created_by)
                        values (:id, :t, :e, 'UPLOAD', 'intake.import_file', 'bal.csv', 'text/csv', :s, :sha, :u)
                        """)
                .param("id", document).param("t", f.tenant).param("e", f.entity).param("s", content.length)
                .param("sha", sha).param("u", f.user).update();
        UUID file = Ids.newId();
        f.owner.sql("""
                        insert into intake.import_file (id, tenant_id, entity_id, file_name, content_type, size_bytes,
                            sha256, document_id, kind, counterparty_party_id, state, uploaded_by, uploaded_at,
                            state_changed_at)
                        values (:id, :t, :e, 'bal.csv', 'text/csv', :s, :sha, :d, 'BALANCE_REPORT', :p, 'UPLOADED',
                                :u, :at, :at)
                        """)
                .param("id", file).param("t", f.tenant).param("e", f.entity).param("s", content.length)
                .param("sha", sha).param("d", document).param("p", provider).param("u", f.user)
                .param("at", Timestamp.from(AT)).update();
        UUID statement = Ids.newId();
        long total = lines.values().stream().mapToLong(Long::longValue).sum();
        f.owner.sql("""
                        insert into intake.statement (id, tenant_id, entity_id, import_file_id, kind,
                            counterparty_party_id, statement_ref, statement_key, period_start, period_end,
                            statement_date, revision, state, oracle_method, currency, computed_net_minor, line_count,
                            lines_hash, published_at, state_changed_at, created_at)
                        values (:id, :t, :e, :file, 'BALANCE_REPORT', :p, 'BAL-11', :key, date '2026-11-01',
                                date '2026-11-30', date '2026-11-30', 1, 'PUBLISHED', 'ROW_IDENTITY', 'EGP', :net, :n,
                                encode(sha256(convert_to(cast(:id as text), 'UTF8')), 'hex'), :at, :at, :at)
                        """)
                .param("id", statement).param("t", f.tenant).param("e", f.entity).param("file", file)
                .param("p", provider).param("key", "BAL:" + statement).param("net", total)
                .param("n", lines.size()).param("at", Timestamp.from(AT)).update();
        int no = 0;
        for (var line : lines.entrySet()) {
            no++;
            f.owner.sql("""
                            insert into intake.statement_line (id, tenant_id, entity_id, statement_id, line_no,
                                line_type, line_key, line_hash, source_row, txn_date, value_date, awb, awb_normalized,
                                amount_minor, currency, payload, created_at)
                            values (:id, :t, :e, :s, :no, 'PARCEL', :key, encode(sha256(convert_to(cast(:id as text), 'UTF8')), 'hex'), :no,
                                    date '2026-11-30', date '2026-11-30', :awb, :awb, :amount, 'EGP', '{}'::jsonb, :at)
                            """)
                    .param("id", Ids.newId()).param("t", f.tenant).param("e", f.entity).param("s", statement)
                    .param("no", no).param("key", "L" + no).param("awb", line.getKey())
                    .param("amount", line.getValue()).param("at", Timestamp.from(AT)).update();
        }
        return statement;
    }

    @Test
    void providerReports() throws Exception {
        ReportingFixture f = ReportingFixture.empty();
        String code = f.parties.keySet().stream().filter(c -> !c.startsWith("BANK-")).sorted().findFirst()
                .orElseThrow();
        UUID provider = f.parties.get(code);
        UUID order = order(f, "SB9001");
        shipment(f, order, "AWB1001", provider, 1_000);
        shipment(f, order, "AWB1002", provider, 500);
        f.journal("OrderDelivered", "AWB1001", LocalDate.of(2026, 11, 21), "Delivered",
                List.of(new Line("1200", 1_000, "SHIPMENT:AWB1001", code), Line.of("4100", -1_000)));
        f.journal("OrderDelivered", "AWB1002", LocalDate.of(2026, 11, 21), "Delivered",
                List.of(new Line("1200", 500, "SHIPMENT:AWB1002", code), Line.of("4100", -500)));
        f.rebuildOpenItems();
        Map<String, Long> reported = new HashMap<>();
        reported.put("AWB1001", 800L);
        reported.put("AWB1003", 300L);
        UUID statement = balanceReport(f, provider, reported);

        JsonNode tie = getJson(f, "/api/reports/providers", "view", "BALANCE_TIEOUT");
        assertThat(tie.get("rows")).hasSize(1);
        JsonNode row = tie.get("rows").get(0);
        assertThat(row.get("statementId").asString()).isEqualTo(statement.toString());
        assertThat(row.get("reportedMinor").asLong()).isEqualTo(1_100);
        assertThat(row.get("bookMinor").asLong()).isEqualTo(1_500);
        assertThat(row.get("differenceMinor").asLong()).isEqualTo(-400);
        assertThat(row.get("flagged").asBoolean()).isTrue();
        assertThat(row.get("awbDifferences").asLong()).isEqualTo(3);
        Map<String, String> reasons = new HashMap<>();
        tie.get("lines").forEach(l -> reasons.put(l.get("awb").asString(), l.get("reason").asString()));
        assertThat(reasons).containsEntry("AWB1001", "AMOUNT").containsEntry("AWB1002", "MISSING_IN_REPORT")
                .containsEntry("AWB1003", "MISSING_IN_BOOKS");

        JsonNode score = getJson(f, "/api/reports/providers", "view", "SCORECARD", "from", "2026-11", "to", "2026-11");
        assertThat(score.get("rows")).hasSize(1);
        assertThat(score.get("rows").get(0).get("parcelsDelivered").asLong()).isEqualTo(2);
        assertThat(score.get("rows").get(0).get("rto").get("n").asLong()).isEqualTo(2);
        assertThat(score.get("rows").get(0).get("rto").get("k").asLong()).isZero();

        f.exception(code, "AWB1001", "OPEN", 200, LocalDate.of(2026, 12, 10));
        f.exception(code, "AWB1002", "EXPIRED", 100, LocalDate.of(2026, 12, 12));
        JsonNode leakage = getJson(f, "/api/reports/providers", "view", "LEAKAGE");
        assertThat(leakage.get("rows")).hasSize(1);
        assertThat(leakage.get("totals").get("claimableMinor").asLong()).isEqualTo(300);
        assertThat(leakage.get("totals").get("expiredMinor").asLong()).isEqualTo(100);

        mvc.perform(get("/api/reports/providers").param("view", "NOPE")
                        .with(session(f.tenant, f.user, List.of(f.entity), "reports:read")))
                .andExpect(status().is(422));
        // isolation: another tenant sees nothing
        ReportingFixture other = ReportingFixture.empty();
        assertThat(getJson(other, "/api/reports/providers", "view", "BALANCE_TIEOUT").get("rows")).isEmpty();
    }

    // --- Zoho export ----------------------------------------------------------------------------------------------------

    JsonNode export(ReportingFixture f, String scope, int expectedStatus) throws Exception {
        String body = "{\"target\":\"ZOHO_BOOKS_JOURNAL_CSV\",\"period\":\"2026-11\",\"scope\":\"" + scope + "\"}";
        return json.readTree(mvc.perform(post("/api/exports").contentType(MediaType.APPLICATION_JSON).content(body)
                        .with(session(f.tenant, f.user, List.of(f.entity), "exports:run")).with(xsrf()))
                .andExpect(status().is(expectedStatus)).andReturn().getResponse()
                .getContentAsString(StandardCharsets.UTF_8));
    }

    @Test
    void zohoExportFullScopeAndClosedPeriodReuse() throws Exception {
        ReportingFixture f = ReportingFixture.build();
        JsonNode refused = export(f, "FULL", 409);
        assertThat(refused.get("code").asString()).isEqualTo("books_mode_required");
        books(f);
        JsonNode first = export(f, "FULL", 201);
        assertThat(first.get("reused").asBoolean()).isFalse();
        assertThat(first.get("tieOut").get("state").asString()).isEqualTo(ExportTieOut.MATCHES);
        String content = f.owner.sql("""
                        select convert_from(b.bytes, 'UTF8') from document d join document_blob b on b.sha256 = d.sha256
                        where d.id = :id
                        """).param("id", UUID.fromString(first.get("documentId").asString()))
                .query(String.class).single();
        assertThat(content).startsWith("﻿Journal Date,Reference Number,Notes,Journal Type,Currency,Exchange Rate,"
                + "Account,Description,Contact Name,Debit,Credit");
        long postings = f.owner.sql("select count(*) from ledger.posting where entity_id = :e and period_id = :p")
                .param("e", f.entity).param("p", f.periods.get("2026-11")).query(Long.class).single();
        assertThat(first.get("lineCount").asLong()).isEqualTo(postings);

        // close November: the export of the close is stored once and reused
        f.owner.sql("update ledger.fiscal_period set status = 'CLOSED', closed_at = now(), close_count = 1 where id = :p")
                .param("p", f.periods.get("2026-11")).update();
        JsonNode closed = export(f, "FULL", 201);
        assertThat(closed.get("subjectKey").asString()).endsWith(":c1");
        JsonNode again = export(f, "FULL", 200);
        assertThat(again.get("reused").asBoolean()).isTrue();
        assertThat(again.get("checksumSha256").asString()).isEqualTo(closed.get("checksumSha256").asString());
        // a re-close makes c2
        f.owner.sql("update ledger.fiscal_period set close_count = 2 where id = :p")
                .param("p", f.periods.get("2026-11")).update();
        assertThat(export(f, "FULL", 201).get("subjectKey").asString()).endsWith(":c2");
        // SUBLEDGER keeps its own key space
        assertThat(export(f, "SUBLEDGER", 201).get("subjectKey").asString())
                .startsWith("export:ZOHO_BOOKS_JOURNAL_CSV:");
    }

    // --- daily flash ----------------------------------------------------------------------------------------------------

    @Test
    void dailyFlashTilesAndOutbox() throws Exception {
        ReportingFixture f = ReportingFixture.build();
        f.approval("PENDING", 12_345);
        f.owner.sql("""
                        update legal_entity set settings = jsonb_set(settings, '{dailyFlash}',
                            jsonb_build_object('recipientUserIds', jsonb_build_array(cast(:u as text))))
                        where id = :e
                        """).param("u", f.user.toString()).param("e", f.entity).update();
        JsonNode flash = getJson(f, "/api/reports/daily-flash");
        assertThat(flash.get("reportDate").asString())
                .isEqualTo(ReportingFixture.TODAY.minusDays(1).toString());
        assertThat(flash.get("tiles").get("approvalsWaiting").get("count").asLong()).isEqualTo(1);
        assertThat(flash.get("tiles").get("moneyAccounts")).isNotEmpty();
        assertThat(flash.get("recipients").get("count").asInt()).isEqualTo(1);
        assertThat(flash.get("recipients").get("includesMe").asBoolean()).isTrue();

        // the fixture user has no role grant yet: not eligible
        int sent = app.mizan.platform.tenancy.EntityScope.callWithAll(f.tenant,
                () -> flashes.send(f.entity, ReportingFixture.TODAY));
        assertThat(sent).isZero();
        f.owner.sql("""
                        insert into role_grant (id, tenant_id, user_id, role, entity_ids, valid_from, granted_by, state)
                        values (gen_random_uuid(), :t, :u, 'finance_manager', null, date '2026-01-01', :g, 'ACTIVE')
                        """).param("t", f.tenant).param("u", f.user)
                .param("g", app.mizan.platform.tenancy.TestTenants.createUser(f.tenant, "granter", "Granter"))
                .update();
        assertThat(app.mizan.platform.tenancy.EntityScope.callWithAll(f.tenant,
                () -> flashes.send(f.entity, ReportingFixture.TODAY))).isEqualTo(1);
        assertThat(app.mizan.platform.tenancy.EntityScope.callWithAll(f.tenant,
                () -> flashes.send(f.entity, ReportingFixture.TODAY))).isZero();
        assertThat(f.owner.sql("select count(*) from document where kind = 'EMAIL' and subject_type = 'daily-flash' "
                + "and tenant_id = :t").param("t", f.tenant).query(Long.class).single()).isEqualTo(1);
    }
}
