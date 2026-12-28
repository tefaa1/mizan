package app.mizan.tax;

import static app.mizan.platform.tenancy.TestTenants.createUser;
import static app.mizan.platform.tenancy.TestTenants.owner;
import static app.mizan.platform.tenancy.TestTenants.session;
import static app.mizan.platform.tenancy.TestTenants.xsrf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import app.mizan.ledger.TestBooks;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.jobs.JobHandler;
import app.mizan.platform.jobs.TestJobRunners;
import app.mizan.platform.tenancy.PlatformDataTest;
import app.mizan.tax.internal.KsaFixtures;
import app.mizan.tax.internal.QrTlv;
import app.mizan.tax.mock.EtaMockStore;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Lane TAX end to end on Postgres: ETA mock sync into RECEIVED rows and draft-bill jobs, the VAT return build, drill,
 * lock (snapshot, watermark, settlement event, TAX payment request) and guards, and KSA UBL/QR evidence.
 */
@PlatformDataTest
class TaxIT {

    @Autowired
    MockMvc mvc;
    @Autowired
    ApplicationContext context;
    @Autowired
    EtaMockStore eta;
    @Autowired
    JsonMapper json;

    // ------------------------------------------------------------------------------------------------- ETA sync

    @Test
    void etaSyncStoresReceivedDocumentsOnceAndRequestsDraftBills() throws Exception {
        TestBooks books = TestBooks.install(context);
        UUID user = createUser(books.tenant(), "accountant", "Amira");
        String taxpayer = String.format("9%08d", new java.util.Random().nextInt(100_000_000));
        owner().sql("update legal_entity set settings = settings || jsonb_build_object('taxId', cast(:tp as text)) where id = :e")
                .param("tp", taxpayer).param("e", books.entity()).update();
        owner().sql("""
                        insert into connector (id, tenant_id, kind, code, name, state, config, created_at)
                        values (:id, :t, 'ETA_MOCK', 'ETA', 'ETA (mock)', 'ACTIVE',
                                jsonb_build_object('taxpayerId', cast(:tp as text), 'entityId', cast(:e as text)), now())
                        """)
                .param("id", Ids.newId()).param("t", books.tenant()).param("e", books.entity()).param("tp", taxpayer)
                .update();
        owner().sql("""
                        insert into party (id, tenant_id, kind, code, name_en, name_ar, tax_id)
                        values (:id, :t, 'SUPPLIER', 'DELTA-PACK', 'Delta Packaging', 'دلتا', '100200300')
                        """).param("id", Ids.newId()).param("t", books.tenant()).update();
        for (int i = 1; i <= 3; i++) {
            JsonNode doc = app.mizan.tax.internal.TaxParsersTest.etaInvoice();
            ((tools.jackson.databind.node.ObjectNode) doc).put("uuid", "ETA-" + books.entity() + "-" + i)
                    .put("internalID", "DP-" + i).put("dateTimeReceived", "2026-11-2" + i + "T08:00:00Z");
            ((tools.jackson.databind.node.ObjectNode) doc.path("receiver")).put("id", taxpayer);
            eta.register(doc);
        }
        mvc.perform(post("/api/e-invoices").contentType(MediaType.APPLICATION_JSON).with(xsrf())
                        .header("X-Mizan-Entity", books.entity().toString())
                        .content("{\"action\":\"SYNC\",\"direction\":\"RECEIVED\",\"from\":\"2026-11-01\",\"to\":\"2026-11-30\"}")
                        .with(session(books.tenant(), user, List.of(books.entity()), "tax:prepare")))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("QUEUED"));
        JobHandler sync = context.getBeansOfType(JobHandler.class).values().stream()
                .filter(h -> h.type().equals(TaxJobs.SYNC_ETA)).findFirst().orElseThrow();
        TestJobRunners.runDue(context, sync);
        assertThat(count("select count(*) from tax.e_invoice_document where entity_id = :e and direction = 'RECEIVED'",
                books.entity())).isEqualTo(3);
        assertThat(count("select count(*) from work_item where tenant_id = :e and type = 'payables.create-draft-bill'",
                books.tenant())).isEqualTo(3);
        // a re-sync of the same window stores nothing twice
        mvc.perform(post("/api/e-invoices").contentType(MediaType.APPLICATION_JSON).with(xsrf())
                        .header("X-Mizan-Entity", books.entity().toString())
                        .content("{\"action\":\"SYNC\",\"direction\":\"RECEIVED\",\"from\":\"2026-11-01\",\"to\":\"2026-11-30\"}")
                        .with(session(books.tenant(), user, List.of(books.entity()), "tax:prepare")))
                .andExpect(status().isAccepted());
        TestJobRunners.runDue(context, sync);
        assertThat(count("select count(*) from tax.e_invoice_document where entity_id = :e", books.entity()))
                .isEqualTo(3);
        mvc.perform(get("/api/e-invoices").param("direction", "RECEIVED").param("limit", "2")
                        .header("X-Mizan-Entity", books.entity().toString())
                        .with(session(books.tenant(), user, List.of(books.entity()), "tax:read")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(2)))
                .andExpect(jsonPath("$.items[0].vatMinor").value(397_600))
                .andExpect(jsonPath("$.items[0].counterpartyPartyId").isNotEmpty());
    }

    // ------------------------------------------------------------------------------------------------ VAT return

    @Test
    void vatReturnBuildsDrillsLocksAndGuards() throws Exception {
        TestBooks books = TestBooks.install(context);
        UUID user = createUser(books.tenant(), "accountant", "Amira");
        owner().sql("""
                        insert into party (id, tenant_id, kind, code, name_en, name_ar)
                        values (:id, :t, 'TAX_AUTHORITY', 'ETA', 'Egyptian Tax Authority', 'مصلحة الضرائب')
                        """).param("id", Ids.newId()).param("t", books.tenant()).update();
        LocalDate d = LocalDate.of(2026, 11, 20);
        journal(books, d, 1, new Object[][] {{"2110", 11_400L, null, null}, {"4100", -10_000L, "EG-VAT-14", "BASE"},
                {"2200", -1_400L, "EG-VAT-14", "TAX"}});
        journal(books, d, 2, new Object[][] {{"6410", 5_000L, "EG-VAT-14-IN", "BASE"},
                {"1400", 700L, "EG-VAT-14-IN", "TAX"}, {"2110", -5_700L, null, null}});
        UUID period = owner().sql("select id from ledger.fiscal_period where entity_id = :e and code = '2026-11'")
                .param("e", books.entity()).query(UUID.class).single();
        var auth = session(books.tenant(), user, List.of(books.entity()), "tax:read", "tax:prepare", "tax:lock");
        String body = mvc.perform(post("/api/vat-returns").contentType(MediaType.APPLICATION_JSON).with(xsrf())
                        .header("X-Mizan-Entity", books.entity().toString()).with(auth)
                        .content("{\"kind\":\"VAT\",\"periodId\":\"" + period + "\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.state").value("DRAFT"))
                .andReturn().getResponse().getContentAsString();
        JsonNode built = json.readTree(body);
        assertThat(box(built, "O2")).isEqualTo(1_400);
        assertThat(box(built, "I2")).isEqualTo(700);
        assertThat(built.path("netMinor").asLong()).isEqualTo(700);
        String id = built.path("id").asString();
        mvc.perform(get("/api/vat-returns/" + id).param("box", "O2")
                        .header("X-Mizan-Entity", books.entity().toString()).with(auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lines", hasSize(1)))
                .andExpect(jsonPath("$.lines[0].amountMinor").value(1_400));
        // a December return cannot be built before December ends
        UUID dec = owner().sql("select id from ledger.fiscal_period where entity_id = :e and code = '2026-12'")
                .param("e", books.entity()).query(UUID.class).single();
        mvc.perform(post("/api/vat-returns").contentType(MediaType.APPLICATION_JSON).with(xsrf())
                        .header("X-Mizan-Entity", books.entity().toString()).with(auth)
                        .content("{\"kind\":\"VAT\",\"periodId\":\"" + dec + "\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("period_not_ended"));
        int version = transition(books, auth, id, built.path("version").asInt(), "REVIEWED", 200);
        // a stale version is refused
        transition(books, auth, id, version - 1, "LOCKED", 412);
        version = transition(books, auth, id, version, "LOCKED", 200);
        JsonNode locked = json.readTree(mvc.perform(get("/api/vat-returns/" + id)
                        .header("X-Mizan-Entity", books.entity().toString()).with(auth))
                .andReturn().getResponse().getContentAsString());
        assertThat(locked.path("state").asString()).isEqualTo("LOCKED");
        assertThat(locked.path("snapshotVerified").asBoolean()).isTrue();
        assertThat(locked.path("ledgerTiesOut").asBoolean()).isTrue();
        assertThat(locked.path("watermark").path("entitySeq").asLong()).isEqualTo(2);
        assertThat(count("""
                select count(*) from ledger.business_event where entity_id = :e and event_type = 'VatReturnLocked'
                """, books.entity())).isEqualTo(1);
        assertThat(count("select count(*) from work_item where tenant_id = :e and type = 'payables.request-tax-payment'",
                books.tenant())).isEqualTo(1);
        // the locked row is immutable in the database (MZ022)
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> owner().sql(
                        "update tax.vat_return set boxes = '[]'::jsonb where id = cast(:id as uuid)").param("id", id)
                .update()).hasMessageContaining("locked");
        // a late posting into November flows into the next return, not this one
        journal(books, d, 3, new Object[][] {{"2110", 1_140L, null, null}, {"4100", -1_000L, "EG-VAT-14", "BASE"},
                {"2200", -140L, "EG-VAT-14", "TAX"}});
        mvc.perform(get("/api/vat-returns/" + id).header("X-Mizan-Entity", books.entity().toString()).with(auth))
                .andExpect(jsonPath("$.ledgerTiesOut").value(true));
        transition(books, auth, id, version, "FILED", 422);
        mvc.perform(post("/api/vat-returns/" + id + "/transitions").contentType(MediaType.APPLICATION_JSON)
                        .with(xsrf()).header("X-Mizan-Entity", books.entity().toString()).with(auth)
                        .header("If-Match", "\"" + version + "\"")
                        .content("{\"to\":\"FILED\",\"filingReference\":\"ETA-2026-11-001\",\"filedOn\":\"2026-12-01\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("FILED"));
    }

    // ------------------------------------------------------------------------------------------------ KSA evidence

    @Test
    void ksaUblUploadParsesChecksAndDedupes() throws Exception {
        UUID tenant = app.mizan.platform.tenancy.TestTenants.createTenant("REAL");
        UUID entity = app.mizan.platform.tenancy.TestTenants.createEntity(tenant, "SA01");
        owner().sql("""
                        update legal_entity set country_pack = 'KSA', functional_currency = 'SAR', mode = 'BOOKS',
                               time_zone = 'Asia/Riyadh', settings = settings || '{"vatNumber": "311111111111113"}'::jsonb
                        where id = :e
                        """).param("e", entity).update();
        app.mizan.platform.tenancy.EntityScope.evictAll(tenant);
        UUID user = createUser(tenant, "accountant", "Amira");
        var tx = new org.springframework.transaction.support.TransactionTemplate(
                context.getBean(org.springframework.transaction.PlatformTransactionManager.class));
        app.mizan.platform.tenancy.TestTenants.asSystem(tx, tenant, status -> {
            context.getBean(TaxSetup.class).installCountryPack("KSA");
            return null;
        });
        UUID supplier = Ids.newId();
        owner().sql("""
                        insert into party (id, tenant_id, kind, code, name_en, name_ar, tax_id)
                        values (:id, :t, 'SUPPLIER', 'RSF', 'Red Sea Freight', 'البحر الأحمر', '300000000000003')
                        """).param("id", supplier).param("t", tenant).update();
        var auth = session(tenant, user, List.of(entity), "tax:read", "tax:prepare");
        byte[] xml = KsaFixtures.ubl("RSF-INV-2026-1187", "5450.00", true).getBytes(StandardCharsets.UTF_8);
        MockMultipartFile file = new MockMultipartFile("file", "rsf.xml", "application/xml", xml);
        String key = UUID.randomUUID().toString();
        mvc.perform(multipart("/api/e-invoices").file(file).with(xsrf()).with(auth)
                        .header("X-Mizan-Entity", entity.toString()).header("Idempotency-Key", key))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.evidenceStatus").value("VALID"))
                .andExpect(jsonPath("$.draftBillRequested").value(true))
                .andExpect(jsonPath("$.document.vatMinor").value(81_750))
                .andExpect(jsonPath("$.document.counterpartyPartyId").value(supplier.toString()));
        mvc.perform(multipart("/api/e-invoices").file(file).with(xsrf()).with(auth)
                        .header("X-Mizan-Entity", entity.toString()).header("Idempotency-Key", UUID.randomUUID().toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.duplicateOf").isNotEmpty());
        // XXE: any DOCTYPE is refused before parsing
        byte[] xxe = ("<?xml version=\"1.0\"?><!DOCTYPE x [<!ENTITY e SYSTEM \"file:///etc/hosts\">]>"
                + "<Invoice xmlns=\"urn:oasis:names:specification:ubl:schema:xsd:Invoice-2\">&e;</Invoice>")
                .getBytes(StandardCharsets.UTF_8);
        mvc.perform(multipart("/api/e-invoices").file(new MockMultipartFile("file", "x.xml", "application/xml", xxe))
                        .with(xsrf()).with(auth).header("X-Mizan-Entity", entity.toString())
                        .header("Idempotency-Key", UUID.randomUUID().toString()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("xml_doctype_forbidden"));
        // a QR whose VAT differs from the bill is a MISMATCH
        UUID bill = Ids.newId();
        // payables.fn_bill_totals_guard reads new.bill_id on bill rows too (a PAY lane defect): insert with triggers off
        owner().sql("""
                        do $do$ begin
                        set local session_replication_role = replica;
                        insert into payables.bill (id, tenant_id, entity_id, number, kind, state, party_id, party_kind,
                                                   vendor_invoice_number, bill_date, received_on, due_date, currency,
                                                   category, net_minor, vat_minor, total_minor, source,
                                                   evidence_status, created_by)
                        values ('%s', '%s', '%s', 'BILL-1', 'INVOICE', 'DRAFT', '%s', 'SUPPLIER', 'RSF-77',
                                '2026-11-29', '2026-11-30', '2026-12-29', 'SAR', 'OTHER', 545000, 81750, 626750,
                                'MANUAL', 'MISSING', '%s');
                        end $do$
                        """.formatted(bill, tenant, entity, supplier, user)).update();
        String qr = QrTlv.encode("Red Sea Freight", "300000000000003", "2026-11-29T10:15:00Z", "6267.50", "817.00");
        mvc.perform(multipart("/api/e-invoices").param("billId", bill.toString()).param("qrText", qr).with(xsrf())
                        .with(auth).header("X-Mizan-Entity", entity.toString())
                        .header("Idempotency-Key", UUID.randomUUID().toString()))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.evidenceStatus").value("MISMATCH"))
                .andExpect(jsonPath("$.billId").value(bill.toString()));
    }

    // --------------------------------------------------------------------------------------------------- helpers

    private int transition(TestBooks books, org.springframework.test.web.servlet.request.RequestPostProcessor auth,
            String id, int version, String to, int expected) throws Exception {
        var result = mvc.perform(post("/api/vat-returns/" + id + "/transitions").contentType(MediaType.APPLICATION_JSON)
                        .with(xsrf()).header("X-Mizan-Entity", books.entity().toString()).with(auth)
                        .header("If-Match", "\"" + version + "\"").content("{\"to\":\"" + to + "\"}"))
                .andExpect(status().is(expected)).andReturn();
        return expected == 200 ? json.readTree(result.getResponse().getContentAsString()).path("version").asInt()
                : version;
    }

    private static long box(JsonNode detail, String box) {
        for (JsonNode b : detail.path("boxes")) {
            if (box.equals(b.path("box").asString())) {
                return b.path("amountMinor").asLong();
            }
        }
        return 0;
    }

    private static long count(String sql, UUID id) {
        return owner().sql(sql).param("e", id).query(Long.class).single();
    }

    /** A numbered journal with tax-tagged postings: rows of {account code, functional minor, taxCode, taxRole}. */
    private static void journal(TestBooks books, LocalDate date, long seq, Object[][] lines) {
        UUID period = owner().sql("""
                        select id from ledger.fiscal_period where entity_id = :e and kind = 'REGULAR'
                          and :d between start_date and end_date
                        """).param("e", books.entity()).param("d", date).query(UUID.class).single();
        UUID journal = Ids.newId();
        Timestamp at = Timestamp.from(Instant.parse("2026-12-01T10:00:00Z"));
        owner().sql("""
                        insert into ledger.journal (id, tenant_id, entity_id, period_id, document_date, kind,
                                                    source_module, source_type, source_id, description, created_at,
                                                    entity_seq)
                        values (:id, :t, :e, :p, :d, 'ADJUSTMENT', 'test', 'fixture', :id, 'tax test', :at, :seq)
                        """).param("id", journal).param("t", books.tenant()).param("e", books.entity())
                .param("p", period).param("d", date).param("at", at).param("seq", seq).update();
        StringBuilder sql = new StringBuilder("""
                insert into ledger.posting (id, tenant_id, entity_id, journal_id, line_no, account_id, txn_currency,
                                            txn_amount_minor, functional_amount_minor, document_date, period_id,
                                            created_at, tax_code, tax_role, tax_key, open_item_key)
                values
                """);
        java.util.Map<String, Object> params = new java.util.LinkedHashMap<>();
        for (int no = 1; no <= lines.length; no++) {
            Object[] l = lines[no - 1];
            sql.append(no > 1 ? ",\n" : "").append(
                    "(:id%1$d, :t, :e, :j, %1$d, :a%1$d, 'EGP', :m%1$d, :m%1$d, :d, :p, :at, :tc%1$d, :tr%1$d, :tk%1$d, :ok%1$d)"
                            .formatted(no));
            params.put("id" + no, Ids.newId());
            params.put("a" + no, books.account((String) l[0]));
            params.put("m" + no, l[1]);
            params.put("tc" + no, l[2]);
            params.put("tr" + no, l[3]);
            params.put("tk" + no, l[3] == null ? null : "TEST:" + journal);
            params.put("ok" + no, "2110".equals(l[0]) ? "BILL:TEST-" + seq : null);
        }
        var spec = owner().sql(sql.toString()).param("t", books.tenant()).param("e", books.entity())
                .param("j", journal).param("d", date).param("p", period).param("at", at);
        for (var entry : params.entrySet()) {
            spec = spec.param(entry.getKey(), entry.getValue());
        }
        spec.update();
    }
}
