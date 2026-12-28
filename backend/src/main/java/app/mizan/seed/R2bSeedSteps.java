package app.mizan.seed;

import app.mizan.intake.IntakeApi;
import app.mizan.intake.StatementKind;
import app.mizan.ledger.FxRates;
import app.mizan.platform.audit.AuditChainRun;
import app.mizan.platform.audit.AuditChainer;
import app.mizan.platform.demo.SeedTenants;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.jobs.JobQueue;
import app.mizan.platform.party.Parties;
import app.mizan.platform.tenancy.EntityScope;
import app.mizan.platform.security.ConditionalOnDemoMode;
import app.mizan.platform.webhooks.ConnectorView;
import app.mizan.platform.webhooks.Connectors;
import app.mizan.platform.webhooks.WebhookIntake;
import app.mizan.seed.generator.Catalog;
import app.mizan.seed.generator.GeneratedWorld;
import app.mizan.seed.generator.WorldFiles;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * R2b's seed steps (docs/spec/r2b.md 9.2): the {@code month-end} SEED tenant, a clone of the verified {@code going-live}
 * seed driven through go-live, the bank and claim work of the R1 tour and the November evidence to Monday 7 December,
 * with November still open. The steps act on EG01 through the real HTTP API; the clone stays a private SANDBOX (not in
 * the pool) until {@link #promote}. Deviations are the integrator decisions D-S16 and following
 * (docs/spec/r2-contracts-notes.md).
 */
@Component
@ConditionalOnDemoMode
class R2bSeedSteps extends SeedSteps {

    private static final Logger log = LoggerFactory.getLogger(R2bSeedSteps.class);
    private static final String XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
    static final String SCENARIO = "month-end";
    static final LocalDate GO_LIVE = SeedIds.BUSINESS_DATE;
    static final LocalDate MONTH_END = LocalDate.of(2026, 11, 30);
    static final LocalDate TODAY = LocalDate.of(2026, 12, 7);
    private static final String LATE_AWB = "SW49908447";
    /** The planted coverage gaps (9.4): an order without its receipt, one without its return receipt, a stray one. */
    static final String NO_RECEIPT = "SB8240";
    static final String NO_RETURN_RECEIPT = "SB7555";
    static final String STRAY_RECEIPT = "SB9999";

    private final SeedWorld world;
    private final SeedTenants tenants;
    private final FxRates rates;
    private final JobQueue jobs;
    private final ObjectNode labels = JsonMapper.builder().build().createObjectNode();

    R2bSeedSteps(SeedHttp http, SeedWorld world, JdbcClient jdbc, JsonMapper json, IntakeApi intake, Parties parties,
            Connectors connectors, WebhookIntake webhooks, SeedTenants tenants, FxRates rates, JobQueue jobs) {
        super(http, jdbc, json, intake, parties, connectors, webhooks);
        this.world = world;
        this.tenants = tenants;
        this.rates = rates;
        this.jobs = jobs;
        this.tenant = SeedIds.MONTH_END_TENANT;
    }

    /** Clones the verified going-live seed; the caller then points the hooks at the clone and calls {@link #run}. */
    void cloneSeed() {
        tenants.cloneForBuild(SeedIds.TENANT, SeedIds.MONTH_END_TENANT, "Sahra Botanicals (fictional)");
    }

    void promote() {
        tenants.promote(SeedIds.MONTH_END_TENANT, SCENARIO);
    }

    void run(Hooks hooks) {
        this.h = hooks;
        long t0 = System.nanoTime();
        this.entity = h.inSeed(() -> jdbc.sql("select id from legal_entity where code = 'EG01'").query(UUID.class)
                .single());
        partiesAndSettings();
        goLive();
        statements();
        claim();
        matches();
        spotChecks();
        ratesAndRecurring();
        reverseChargeBill();
        lateOrder();
        issuedDocuments();
        stockSnapshot();
        etaDocuments();
        advanceClock();
        closeChecks();
        samples();
        auditChain();
        log.info("R2b seed steps done in {} ms", (System.nanoTime() - t0) / 1_000_000);
    }

    private void step(String name) {
        h.settle();
        log.info("R2b seed: {}", name);
    }

    // --- 9.2 (2), (10): tax ids of the couriers, close settings, the daily flash's recipient -----------------------

    private void partiesAndSettings() {
        Map<String, String> taxIds = Map.of("SWIFT", "310112201", "NILE", "310112202", "SHIPHUB", "310112203");
        // providers are not editable through PUT /api/parties (suppliers and employees only)
        taxIds.forEach((code, taxId) -> h.inSeed(() -> jdbc.sql(
                        "update party set tax_id = :tax where code = :code and kind = 'PROVIDER' and tax_id is null")
                .param("tax", taxId).param("code", code).update()));
        JsonNode current = as("admin", GO_LIVE).get("/api/entities/current");
        ObjectNode settings = o();
        settings.putObject("close").put("cashAtCourierThresholdBd", 30).put("feeVatPendingThresholdBd", 10);
        settings.putObject("dailyFlash").putArray("recipientUserIds").add(userId("owner").toString());
        as("admin", GO_LIVE).put("/api/entities/" + entity + "/settings", settings, version(current));
        step("parties and settings");
    }

    static String version(JsonNode body) {
        return body.has("_etag") ? body.get("_etag").asString() : body.path("version").asString();
    }

    // --- 9.2 (3): the Books opening trial balance and the go-live ---------------------------------------------------

    private void goLive() {
        upload(WorldFiles.OPENING_TB, "text/csv", booksOpeningTb(), StatementKind.OPENING_TB, null);
        JsonNode run = as("accountant", GO_LIVE).post("/api/go-live/tie-outs", null);
        if (!"TIED_OUT".equals(run.path("state").asString())) {
            throw new IllegalStateException("The Books opening does not tie out: " + run);
        }
        JsonNode submitted = as("accountant", GO_LIVE).post("/api/go-live/submit", o("note",
                "Opening balances in Books mode (r2b 9.2)"));
        decide(submitted.get("approvalRequestId").asString(), "finance_manager", GO_LIVE, true);
        waitFor("the go-live", () -> as("accountant", GO_LIVE).get("/api/go-live"),
                g -> "POSTED".equals(g.path("state").asString()));
        step("go-live posted");
    }

    /** 9.3: R1's balance-sheet rows, stock and equipment, and the equity they imply. */
    private byte[] booksOpeningTb() {
        List<String[]> rows = new ArrayList<>();
        long balance = 0;
        String[] lines = new String(world.file(WorldFiles.OPENING_TB), StandardCharsets.UTF_8).split("\r?\n");
        for (String line : lines) {
            String[] c = line.split(",", -1);
            if (List.of("1110", "1120", "1200", "1210", "2100").contains(c[0])) {
                rows.add(c);
                balance += minor(c[2]) - minor(c[3]);
            }
        }
        long stock = Catalog.load().products().stream().mapToLong(p -> 300 * p.unitCostMinor()).sum();
        rows.add(new String[] {"1300", "Inventory", SeedFiles.money(stock), ""});
        rows.add(new String[] {"1510", "Warehouse equipment", "360000.00", ""});
        rows.add(new String[] {"1519", "Accumulated depreciation", "", "60000.00"});
        rows.add(new String[] {"3100", "Share capital", "", "500000.00"});
        balance += stock + 36_000_000L - 6_000_000L - 50_000_000L;
        if (balance <= 0) {
            throw new IllegalStateException("The Books opening leaves no retained earnings: " + balance);
        }
        rows.add(new String[] {"3200", "Retained earnings", "", SeedFiles.money(balance)});
        StringBuilder sb = new StringBuilder("account_code,account_name,debit,credit\n");
        rows.forEach(r -> sb.append(String.join(",", r)).append('\n'));
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static long minor(String text) {
        String t = text == null ? "" : text.replace("\"", "").strip();
        return t.isEmpty() ? 0 : new BigDecimal(t).movePointRight(2).longValueExact();
    }

    // --- 9.2 (4): the statements, claim, bank matches and spot checks of the R1 tour --------------------------------

    private void statements() {
        UUID swift = partyId("SWIFT");
        upload("swift-statement-2026-10.csv", "text/csv", StatementKind.REMITTANCE, swift);
        upload("nile-statement-2026-11-26.xlsx", XLSX, StatementKind.REMITTANCE, partyId("NILE"));
        mapNileLayout();
        upload("swift-statement-2026-10-rev2.csv", "text/csv", StatementKind.REMITTANCE, swift);
        upload("pcb-statement-2026-11.xlsx", XLSX, StatementKind.BANK, partyId("PCB"));
        step("statements imported");
    }

    private void mapNileLayout() {
        JsonNode file = importFile("nile-statement-2026-11-26.xlsx");
        if (!"NEEDS_MAPPING".equals(file.path("state").asString())) {
            throw new IllegalStateException("Nile's new layout is " + file.path("state").asString());
        }
        JsonNode dsl;
        try (var in = SeedSteps.class.getClassLoader().getResourceAsStream("intake/templates/nile-xlsx-v2.json")) {
            dsl = json.readTree(in).get("dsl");
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
        JsonNode mapped = as("analyst", GO_LIVE).post("/api/import-files/" + file.get("id").asString() + "/mapping",
                o("kind", "REMITTANCE", "name", "NILE_XLSX_V2", "counterpartyPartyId", partyId("NILE").toString(),
                        "dsl", dsl));
        JsonNode template = mapped.get("template");
        as("analyst", GO_LIVE).post("/api/templates/" + template.get("id").asString() + "/activate",
                o("reason", "Nile's layout since 26 November"), template.path("version").asString());
        h.settle();
    }

    private JsonNode importFile(String fileName) {
        return items(as("accountant", GO_LIVE).get("/api/import-files", Map.of("q", fileName, "size", 50))).stream()
                .filter(f -> fileName.equals(f.path("fileName").asString())).findFirst()
                .orElseThrow(() -> new IllegalStateException("No import file " + fileName));
    }

    private void claim() {
        UUID swift = partyId("SWIFT");
        ArrayNode ids = json.createArrayNode();
        for (JsonNode x : items(as("analyst", GO_LIVE).get("/api/exceptions", Map.of("type",
                "DELIVERED_NOT_REMITTED", "state", "OPEN", "providerPartyId", swift, "limit", 200)))) {
            ids.add(x.get("id").asString());
        }
        if (ids.size() != 3) {
            throw new IllegalStateException("Swift has " + ids.size() + " delivered-not-remitted exceptions, expected 3");
        }
        JsonNode claim = as("analyst", GO_LIVE).post("/api/claims", o("exceptionIds", ids));
        String path = "/api/claims/" + claim.get("id").asString();
        claim = as("analyst", GO_LIVE).post(path + "/submit", o(), version(claim));
        h.drain();
        claim = as("analyst", GO_LIVE).get(path);
        as("analyst", GO_LIVE).post(path + "/acknowledge", o("providerReference", "SWC-2026-1187",
                "acknowledgedOn", GO_LIVE.toString()), version(claim));
        upload(WorldFiles.CLAIM_RESPONSE, "text/csv", StatementKind.COURIER_RESPONSE, swift);
        claim = waitFor("Swift's answer", () -> as("analyst", GO_LIVE).get(path),
                c -> "RESPONDED".equals(c.path("state").asString()));
        long accepted = claim.path("acceptedMinor").asLong();
        as("analyst", GO_LIVE).post(path + "/recoveries", o("kind", "CREDIT_NOTE", "documentNumber",
                "SWF-CN-2026-0042", "documentDate", GO_LIVE.toString(), "currency", "EGP", "netMinor", accepted,
                "vatMinor", 0, "amountMinor", accepted), version(claim));
        h.settle();
        for (JsonNode line : claim.path("lines")) {
            if ("REJECTED".equals(line.path("decision").asString(""))) {
                JsonNode now = as("finance_manager", GO_LIVE).get(path);
                as("finance_manager", GO_LIVE).post(path + "/lines/" + line.get("exceptionId").asString()
                        + "/accept-rejection", o(), version(now));
            }
        }
        waitFor("the claim to close", () -> as("analyst", GO_LIVE).get(path),
                c -> "CLOSED".equals(c.path("state").asString()));
        step("claim closed");
    }

    /** Tarek approves every proposal; the ambiguous PCB credit goes to Nile's statement of 15 November. */
    private void matches() {
        ambiguousCredits();
        for (int round = 0; round < 5; round++) {
            List<JsonNode> pending = items(as("finance_manager", GO_LIVE).get("/api/approval-requests",
                    Map.of("state", "PENDING", "subjectType", "MATCH", "size", 200)));
            if (pending.isEmpty()) {
                break;
            }
            for (JsonNode approval : pending) {
                String path = "/api/match-groups/" + approval.get("subjectId").asString();
                JsonNode group = as("finance_manager", GO_LIVE).get(path);
                as("finance_manager", GO_LIVE).post(path + "/claim", null, version(group));
                decide(approval.get("id").asString(), "finance_manager", GO_LIVE, false);
            }
            h.settle();
        }
        step("bank matches approved");
    }

    /** An ambiguous proposal has no approval request: Amir replaces it with the statement Nile's advice names. */
    private void ambiguousCredits() {
        for (JsonNode line : items(as("analyst", GO_LIVE).get("/api/bank-lines", Map.of("state", "PROPOSED", "limit",
                200)))) {
            JsonNode group = as("analyst", GO_LIVE).get("/api/match-groups/" + line.get("matchGroupId").asString());
            if (!group.path("ambiguous").asBoolean(false)) {
                continue;
            }
            String lineId = line.get("id").asString();
            String key = null;
            String account = null;
            for (JsonNode c : as("analyst", GO_LIVE).get("/api/bank-lines/" + lineId + "/candidates")
                    .path("candidates")) {
                if (c.path("openItemKey").asString("").contains("NE-20261115")) {
                    key = c.get("openItemKey").asString();
                    account = c.path("accountKey").asString(null);
                }
            }
            if (key == null) {
                throw new IllegalStateException("No candidate NE-20261115 for the ambiguous bank line " + line);
            }
            ObjectNode body = o("bankLineIds", List.of(lineId), "note", "Nile's advice names statement NE-20261115",
                    "resolvesMatchGroupId", group.get("id").asString());
            body.putArray("allocations").add(o("accountKey", account, "openItemKey", key, "amountMinor",
                    line.path("amountMinor").asLong()));
            as("analyst", GO_LIVE).post("/api/match-groups", body);
        }
        h.settle();
    }

    private void spotChecks() {
        List<UUID> files = h.inSeed(() -> jdbc.sql("""
                        select f.id from intake.v_import_file f
                                             join intake.v_statement s on s.import_file_id = f.id
                        where f.entity_id = :e and f.state = 'UNVERIFIED' and s.period_start <= date '2026-11-30'
                        """).param("e", entity).query(UUID.class).list());
        for (UUID file : files) {
            JsonNode check = as("accountant", GO_LIVE).post("/api/import-files/" + file + "/spot-check", o());
            decide(check.get("approvalRequestId").asString(), "analyst", GO_LIVE, false);
        }
        step(files.size() + " spot checks");
    }

    // --- 9.2 (5), (6): rates and recurring journals -----------------------------------------------------------------

    private void ratesAndRecurring() {
        h.inSeed(() -> {
            rates.record(d(11, 6), "USD", "EGP", new BigDecimal("48.00"), "SEED", FxRates.Kind.SPOT);
            rates.record(d(11, 15), "USD", "EGP", new BigDecimal("49.35"), "SEED", FxRates.Kind.SPOT);
            return rates.record(MONTH_END, "USD", "EGP", new BigDecimal("49.60"), "SEED", FxRates.Kind.CLOSING);
        });
        recurring("RENT-OVERFLOW-STORE", "ACCRUAL", "EGP", 30, true, "6210", "2410", 1_500_000,
                "Overflow storage unit rent, billed quarterly in arrears (fictional)", "إيجار وحدة التخزين الإضافية");
        recurring("SUB-CLOUDSHELF", "ACCRUAL", "USD", 15, true, "6220", "2410", 30_000,
                "CloudShelf stock app subscription (fictional)", "اشتراك تطبيق المخزون");
        recurring("DEP-WH-EQUIP", "DEPRECIATION", "EGP", 31, false, "6230", "1519", 1_000_000,
                "Depreciation of the warehouse equipment", "إهلاك معدات المخزن");
        step("rates and recurring journals");
    }

    private void recurring(String code, String kind, String currency, int day, boolean autoReverse, String debit,
            String credit, long amountMinor, String nameEn, String nameAr) {
        ObjectNode body = o("code", code, "kind", kind, "currency", currency, "dayOfPeriod", day, "effectiveFrom",
                "2026-11-01", "autoReverse", autoReverse, "nameEn", nameEn, "nameAr", nameAr);
        body.putArray("lines").add(o("accountId", ledgerAccount(debit).toString(), "side", "DEBIT", "amountMinor",
                amountMinor, "description", nameEn)).add(o("accountId", ledgerAccount(credit).toString(), "side",
                        "CREDIT", "amountMinor", amountMinor, "description", nameEn));
        JsonNode created = as("accountant", d(11, 1)).post("/api/recurring-journals", body);
        as("finance_manager", d(11, 1)).post("/api/recurring-journals/" + created.get("id").asString()
                + "/transitions", o("to", "ACTIVE"), version(created));
    }

    /** Orbit's non-resident invoice of 6 November: reverse charge USD 140.00 = EGP 6,720.00 at 48.00 (r2a 9.4). */
    private void reverseChargeBill() {
        UUID id = Ids.newId();
        String number = "ORB-2026-11-0063";
        UUID ads = h.inSeed(() -> jdbc.sql(
                        "select id from ledger.v_account where entity_id = :e and system_key = 'MARKETING_ADS'")
                .param("e", entity).query(UUID.class).single());
        ObjectNode body = o("kind", "INVOICE", "partyId", partyId("ORBIT-ADS").toString(), "vendorInvoiceNumber",
                number, "billDate", "2026-11-06", "receivedOn", "2026-11-06", "currency", "USD", "category",
                "MARKETING", "description", "Sponsored posts, November (fictional)", "acknowledgeDuplicates", false);
        body.putArray("lines").add(o("lineNo", 1, "description", "Sponsored posts", "quantity", 1, "unitPriceMinor",
                100_000, "netMinor", 100_000, "vatMinor", 0, "taxCode", "EG-RC-14", "accountId", ads.toString()));
        JsonNode bill = as("accountant", d(11, 6)).header("If-None-Match", "*")
                .multipartPut("/api/bills/" + id, body, "command", List.of(), null);
        as("accountant", d(11, 6)).post("/api/bills/" + id + "/transitions", o("to", "SUBMITTED"), version(bill));
        for (int level = 0; level < 3; level++) {
            String state = as("accountant", d(11, 6)).get("/api/bills/" + id).path("state").asString();
            if ("APPROVED".equals(state)) {
                step("reverse-charge bill " + number);
                return;
            }
            approve("BILL", id.toString(), level == 0 ? "finance_manager" : "owner", d(11, 6), level > 0, null);
        }
        throw new IllegalStateException("Bill " + number + " was not approved");
    }

    // --- 9.2 (7): the order whose delivery webhook arrives after the close (R2B-LATE-1) -----------------------------

    private void lateOrder() {
        UUID store = null;
        UUID courier = null;
        for (ConnectorView c : h.inSeed(connectors::list)) {
            store = c.code().equals(SeedIds.STORE_CONNECTOR) ? c.id() : store;
            courier = c.code().equals(SeedIds.COURIER_CONNECTOR) ? c.id() : courier;
        }
        GeneratedWorld.Product p = world.world().products().get(3);
        int number = 8447;
        long orderId = 7_700_000_000L + number;
        long cod = 65_000;
        ObjectNode order = SeedFiles.shopifyOrder(json, orderId, number, LocalDateTime.of(2026, 11, 30, 8, 40), p.sku(),
                1, cod);
        order.put("tags", "");
        deliver(store, "orders/create", "r2b|order|" + number, order);
        ObjectNode fulfillment = json.createObjectNode();
        fulfillment.put("id", orderId * 10 + 1).put("order_id", orderId).put("name", "#SB" + number + ".1")
                .put("status", "success").put("created_at", SeedFiles.cairo(LocalDateTime.of(2026, 11, 30, 9, 30)))
                .put("service", "manual").put("tracking_company", "Swift Courier").put("tracking_number", LATE_AWB);
        fulfillment.putArray("tracking_numbers").add(LATE_AWB);
        fulfillment.putNull("shipment_status");
        fulfillment.putArray("line_items").addObject().put("id", orderId * 100 + 1).put("sku", p.sku()).put("quantity",
                1);
        deliver(store, "fulfillments/create", "r2b|fulfil|" + number, fulfillment);
        String[][] timeline = {{"PICKED_UP", "2026-11-30T10:00"}, {"IN_TRANSIT", "2026-11-30T11:00"},
                {"OUT_FOR_DELIVERY", "2026-11-30T14:00"}, {"DELIVERED", "2026-11-30T18:20"}};
        for (int s = 0; s < timeline.length; s++) {
            boolean last = s == timeline.length - 1;
            ObjectNode b = json.createObjectNode();
            b.put("awb", LATE_AWB).put("provider", "SWIFT").put("carrier", "SWIFT").put("kind", "FORWARD")
                    .put("sequence", s + 1).put("status", timeline[s][0])
                    .put("occurredAt", SeedFiles.cairo(LocalDateTime.parse(timeline[s][1])));
            b.putObject("order").put("id", orderId).put("name", "#SB" + number);
            b.putObject("destination").put("governorate", "Cairo").put("city", "Cairo").put("zone", "CAIRO");
            b.put("declaredWeightGrams", 500).put("currency", "EGP").put("codAmountMinor", cod);
            if (last) {
                b.put("collectedCodMinor", cod).put("refusalFeeCollectedMinor", 0);
            } else {
                b.putNull("collectedCodMinor").putNull("refusalFeeCollectedMinor");
            }
            b.putNull("returnReason");
            ObjectNode line = b.putArray("lines").addObject().put("sku", p.sku()).put("quantity", 1);
            if (last) {
                line.put("deliveredQuantity", 1);
            } else {
                line.putNull("deliveredQuantity");
            }
            b.putArray("returnedLines");
            b.putNull("relatedAwb");
            if (last) {
                defer(courier, "shipments/status", "r2b|status|" + LATE_AWB + "#" + (s + 1), b);
            } else {
                deliver(courier, "shipments/status", "r2b|status|" + LATE_AWB + "#" + (s + 1), b);
            }
        }
        labels.putObject("lateOrder").put("orderNumber", "SB" + number).put("awb", LATE_AWB).put("codMinor", cod);
        step("late order " + number);
    }

    private void defer(UUID connectorId, String topic, String idKey, ObjectNode body) {
        String eventId = UUID.nameUUIDFromBytes(idKey.getBytes(StandardCharsets.UTF_8)).toString();
        byte[] bytes = json.writeValueAsBytes(body);
        EntityScope.runWithAll(tenant, () -> webhooks.receiveDeferred(tenant, connectorId,
                connectors.sign(connectorId, eventId, topic, bytes), bytes,
                LocalDateTime.of(2026, 11, 30, 18, 21).atZone(R2aSeedSteps.CAIRO).toInstant()));
    }

    // --- 9.2 (8): e-receipts and the stock count --------------------------------------------------------------------

    /** November's sales and returns per order, exactly as {@code tax.fn_output_coverage} reads the ledger. */
    private static final String VAT_BY_ORDER = """
            with ship as materialized (select s.awb, s.order_id, s.order_number, 'SHIPMENT:' || s.awb as k
                                       from commerce.v_shipment s where s.entity_id = :e),
                 ord as materialized (select o.id, o.order_number, 'REFUND:' || o.id::text as k
                                      from commerce.v_order o where o.entity_id = :e),
                 g as materialized (
                     select coalesce(s.order_number, o.order_number) as order_number, coalesce(s.awb, 'REFUND') as awb,
                            t.tax_role, t.account_system_key, t.account_type, t.functional_amount_minor as amt,
                            t.document_date
                     from ledger.v_tax_posting t left join ship s on s.k = t.tax_key left join ord o on o.k = t.tax_key
                     where t.entity_id = :e and t.period_code = '2026-11'
                       and coalesce(s.order_id, o.id) is not null)
            select 'SALE' as type, ltrim(order_number, '#') as order_number,
                   coalesce(sum(-amt) filter (where tax_role = 'BASE' and account_type = 'INCOME' and amt < 0), 0) as net,
                   sum(-amt) filter (where tax_role = 'TAX' and account_system_key = 'OUTPUT_VAT' and amt < 0) as vat,
                   max(document_date) as issued_on
            from g group by order_number
            having sum(-amt) filter (where tax_role = 'TAX' and account_system_key = 'OUTPUT_VAT' and amt < 0) > 0
            union all
            select 'RETURN', ltrim(order_number, '#'),
                   coalesce(sum(amt) filter (where tax_role = 'BASE' and amt > 0), 0),
                   sum(amt) filter (where tax_role = 'TAX' and account_system_key = 'OUTPUT_VAT' and amt > 0),
                   max(document_date)
            from g group by order_number, awb
            having sum(amt) filter (where tax_role = 'TAX' and account_system_key = 'OUTPUT_VAT' and amt > 0) > 0
            order by 1 desc, 2
            """;

    private void issuedDocuments() {
        List<Map<String, Object>> rows = h.inSeed(() -> jdbc.sql(VAT_BY_ORDER).param("e", entity).query().listOfRows());
        Map<String, Object> largest = rows.stream().filter(r -> "SALE".equals(r.get("type")))
                .max(java.util.Comparator.<Map<String, Object>>comparingLong(r -> num(r, "net") + num(r, "vat"))
                        .thenComparing(r -> String.valueOf(r.get("order_number")))).orElseThrow();
        StringBuilder csv = new StringBuilder(
                "receipt_uuid,receipt_number,issued_at,order_reference,type,net,vat,total,status\n");
        int n = 0;
        boolean noReceipt = false;
        boolean noReturn = false;
        for (Map<String, Object> r : rows) {
            String order = String.valueOf(r.get("order_number"));
            boolean sale = "SALE".equals(r.get("type"));
            if (r == largest) {
                labels.putObject("b2bInvoice").put("orderNumber", order).put("netMinor", num(r, "net"))
                        .put("vatMinor", num(r, "vat"));
                log.info("R2b seed: the B2B invoice is for {}: net {} VAT {}", order, num(r, "net"), num(r, "vat"));
                continue;
            }
            if (sale && NO_RECEIPT.equals(order)) {
                noReceipt = true;
                continue;
            }
            if (!sale && NO_RETURN_RECEIPT.equals(order)) {
                noReturn = true;
                continue;
            }
            n++;
            String ref = n % 3 == 0 ? "#" + order : n % 7 == 0 ? arabicDigits(order) : order;
            receipt(csv, n, String.valueOf(r.get("issued_on")), ref, sale ? "SALE" : "RETURN", num(r, "net"),
                    num(r, "vat"));
        }
        if (!noReceipt || !noReturn) {
            throw new IllegalStateException("The planted coverage orders have no November VAT (" + NO_RECEIPT + " "
                    + noReceipt + ", " + NO_RETURN_RECEIPT + " " + noReturn + ")");
        }
        receipt(csv, n + 1, "2026-11-19", STRAY_RECEIPT, "SALE", 25_000, 3_500);
        upload("ereceipts-2026-11.csv", "text/csv", csv.toString().getBytes(StandardCharsets.UTF_8),
                StatementKind.ISSUED_DOCUMENTS, null);
        step((n + 1) + " e-receipts");
    }

    private static void receipt(StringBuilder csv, int n, String issuedOn, String ref, String type, long net, long vat) {
        csv.append(UUID.nameUUIDFromBytes(("r2b|receipt|" + n).getBytes(StandardCharsets.UTF_8))).append(",POS1-2026-")
                .append(String.format("%06d", n)).append(',').append(issuedOn).append("T20:00:00+02:00,").append(ref)
                .append(',').append(type).append(',').append(SeedFiles.money(net)).append(',')
                .append(SeedFiles.money(vat)).append(',').append(SeedFiles.money(net + vat)).append(",Valid\n");
    }

    private static long num(Map<String, Object> row, String key) {
        return ((Number) row.get(key)).longValue();
    }

    private static String arabicDigits(String text) {
        StringBuilder sb = new StringBuilder();
        text.chars().forEach(c -> sb.append((char) (c >= '0' && c <= '9' ? c - '0' + 0x0660 : c)));
        return sb.toString();
    }

    /**
     * 9.3: the units whose cost the ledger holds at 30 November (300 opening units and every costed movement), minus the
     * units on the road, minus the planted shrinkage, plus the refunded unit that is back but not booked (R2a).
     */
    private void stockSnapshot() {
        Map<String, Long> cost = new TreeMap<>();
        Map<String, Long> units = new TreeMap<>();
        Catalog.load().products().forEach(p -> {
            cost.put(p.sku(), p.unitCostMinor());
            units.put(p.sku(), 300L);
        });
        List<Map<String, Object>> moved = h.inSeed(() -> jdbc.sql("""
                        with ev as (select e.event_type, e.payload
                                    from ledger.v_business_event e
                                             join ledger.v_journal j on j.business_event_id = e.id
                                    where j.entity_id = :e and j.document_date <= date '2026-11-30'
                                      and exists (select 1 from ledger.v_posting p
                                                  where p.journal_id = j.id and p.account_system_key = 'INVENTORY'))
                        select l ->> 'sku' as sku,
                               sum(m.sign * coalesce((l ->> 'costMinor')::bigint, 0))::bigint as cost
                        from ev
                                 cross join lateral (values ('lines', case when ev.event_type
                                         in ('OrderDelivered', 'PartialDelivery') then -1 else 1 end),
                                     ('returnedLines', 1), ('newLines', -1), ('sales', -1), ('returns', 1))
                            as m(member, sign)
                                 cross join lateral jsonb_array_elements(case when jsonb_typeof(ev.payload -> m.member)
                                         = 'array' then ev.payload -> m.member else '[]'::jsonb end) l
                        where l ->> 'sku' is not null
                        group by 1
                        """).param("e", entity).query().listOfRows());
        for (Map<String, Object> m : moved) {
            String sku = String.valueOf(m.get("sku"));
            long unit = cost.getOrDefault(sku, 0L);
            if (unit == 0 || num(m, "cost") % unit != 0) {
                throw new IllegalStateException("Stock movement of " + sku + " is not a whole number of units: " + m);
            }
            units.merge(sku, num(m, "cost") / unit, Long::sum);
        }
        h.inSeed(() -> jdbc.sql("""
                        select sku, sum(qty)::bigint as qty from commerce.fn_goods_in_transit(:e, date '2026-11-30')
                        group by sku
                        """).param("e", entity).query().listOfRows())
                .forEach(t -> units.merge(String.valueOf(t.get("sku")), -num(t, "qty"), Long::sum));
        units.merge("SB-SRM-001", -6L, Long::sum);
        units.merge("SB-CLN-001", -4L, Long::sum);
        long expected = -(6 * cost.get("SB-SRM-001") + 4 * cost.get("SB-CLN-001"));
        String returned = h.inSeed(() -> jdbc.sql("""
                        select l.sku from commerce.v_order_line l join commerce.v_order o on o.id = l.order_id
                        where o.entity_id = :e and ltrim(o.order_number, '#') = :n limit 1
                        """).param("e", entity).param("n", refundOrder()).query(String.class).single());
        units.merge(returned, 1L, Long::sum);
        expected += cost.get(returned);
        StringBuilder csv = new StringBuilder("sku,location,qty_on_hand\n");
        units.forEach((sku, qty) -> csv.append(sku).append(",TRANSIT-WH,").append(qty).append('\n'));
        upload("stock-snapshot-2026-11-30.csv", "text/csv", csv.toString().getBytes(StandardCharsets.UTF_8),
                StatementKind.STOCK_SNAPSHOT, null);
        long counted = units.entrySet().stream().mapToLong(u -> u.getValue() * cost.get(u.getKey())).sum();
        long variance = h.inSeed(() -> jdbc.sql("""
                        select :counted - (select coalesce(sum(b.balance_minor), 0)
                                           from ledger.fn_account_balances(:e, date '2026-11-30') b
                                           where b.account_system_key = 'INVENTORY')
                                   + (select coalesce(sum(g.value_minor), 0)
                                      from commerce.fn_goods_in_transit(:e, date '2026-11-30') g)
                        """).param("counted", counted).param("e", entity).query(Long.class).single());
        if (variance != expected) {
            throw new IllegalStateException("The stock count differs from the books by " + variance + ", expected "
                    + expected);
        }
        ((ObjectNode) labels.withObject("/tour")).putObject("inventoryTrueUp").put("varianceMinor", variance);
        step("stock count, variance " + variance);
    }

    /** The order of R2a's booked-but-unapproved refund (its unit came back on 29 November). */
    private String refundOrder() {
        return h.inSeed(() -> jdbc.sql("""
                        select ltrim(o.order_number, '#') from commerce.v_customer_refund r join commerce.v_order o on o.id = r.order_id
                        where r.entity_id = :e and r.state not in ('PAID', 'CANCELLED') order by r.id limit 1
                        """).param("e", entity).query(String.class).single());
    }

    // --- 9.2 (9): the couriers' fee invoices and the B2B invoice from the ETA mock ----------------------------------

    private void etaDocuments() {
        for (String direction : List.of("RECEIVED", "SENT")) {
            as("accountant", d(12, 3)).post("/api/e-invoices", o("action", "SYNC", "direction", direction,
                    "from", "2026-11-10", "to", "2026-12-03"));
            h.drain();
        }
        step("ETA documents");
        for (JsonNode row : as("accountant", d(12, 3)).get("/api/tax-evidence", Map.of("view", "FEE_INVOICES",
                "keyMonth", "2026-11")).path("feeInvoices")) {
            log.info("R2b seed: fee invoice {}", row);
        }
    }

    // --- 9.2 (11): 7 December, the checks, the audit chain ----------------------------------------------------------

    private void advanceClock() {
        JsonNode clock = as("admin", null).post("/api/demo/clock/advance", o("businessDays", 3));
        if (!TODAY.toString().equals(clock.path("asOfDate").asString())) {
            throw new IllegalStateException("The month-end clock stands at " + clock);
        }
        step("clock at " + TODAY);
    }

    private void closeChecks() {
        UUID period = h.inSeed(() -> jdbc.sql(
                        "select id from ledger.v_fiscal_period where entity_id = :e and code = '2026-11'")
                .param("e", entity).query(UUID.class).single());
        JsonNode result = as("accountant", null).post("/api/periods/" + period + "/procedures/CHECKS", o());
        h.settle();
        Map<String, String> expected = Map.of("bank_reconciled", "FAIL 1", "fee_vat_pending", "WARN",
                "output_coverage", "FAIL 3", "inventory_true_up", "PENDING");
        List<String> wrong = new ArrayList<>();
        for (JsonNode check : result.path("checks")) {
            String key = check.path("checkKey").asString();
            String status = check.path("status").asString();
            String actual = "FAIL".equals(status) ? status + " " + check.path("violations").asLong() : status;
            String want = expected.getOrDefault(key, "PASS");
            log.info("R2b seed: check {} {} {}", key, actual, "PASS".equals(status) ? "" : check.path("evidence"));
            if (!want.equals(actual) && !("PASS".equals(want) && "NOT_APPLICABLE".equals(actual))) {
                wrong.add(key + " is " + actual + ", expected " + want);
            }
        }
        if (result.path("checks").isEmpty() || !wrong.isEmpty()) {
            throw new IllegalStateException("November's checks: " + String.join("; ", wrong) + " " + result);
        }
    }

    private void samples() {
        h.storeSample(entity, "labels-r2b.json", "application/json", json.writerWithDefaultPrettyPrinter()
                .writeValueAsBytes(labels), "R2b ground truth (r2b 9.4)", "-");
    }

    private void auditChain() {
        for (int i = 0; i < 20; i++) {
            h.settle();
            h.inSeed(() -> jobs.enqueue(AuditChainer.JOB, new AuditChainRun()));
            h.drain();
            JsonNode chain = as("auditor", null).get("/api/audit-events", Map.of("size", 1)).path("chain");
            if (!chain.path("intact").asBoolean(false)) {
                throw new IllegalStateException("The audit chain is broken: " + chain);
            }
            if (chain.path("unchainedCount").asLong() == 0) {
                return;
            }
            sleep(500);
        }
        throw new IllegalStateException("The audit chainer did not catch up");
    }

    // --- helpers ----------------------------------------------------------------------------------------------------

    private void upload(String fileName, String contentType, StatementKind kind, UUID counterparty) {
        upload(fileName, contentType, world.file(fileName), kind, counterparty);
    }

    private void upload(String fileName, String contentType, byte[] bytes, StatementKind kind, UUID counterparty) {
        h.upload(entity, fileName, contentType, bytes, kind, counterparty);
        h.settle();
    }

    private void decide(String approvalId, String persona, LocalDate on, boolean stepUp) {
        SeedHttp.As who = as(persona, on);
        if (stepUp) {
            who.steppedUp();
        }
        JsonNode approval = as(persona, on).get("/api/approval-requests/" + approvalId);
        who.post("/api/approval-requests/" + approvalId + "/decisions", o("decision", "APPROVE"), version(approval));
        h.settle();
    }
}
