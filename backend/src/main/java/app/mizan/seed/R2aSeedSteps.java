package app.mizan.seed;

import app.mizan.banking.BankingSeedApi;
import app.mizan.banking.MoneyAccountDetails;
import app.mizan.banking.MoneyAccountKind;
import app.mizan.banking.MoneyAccountSetup;
import app.mizan.banking.MoneyAccountView;
import app.mizan.banking.MoneyAccounts;
import app.mizan.intake.IntakeApi;
import app.mizan.intake.StatementKind;
import app.mizan.ledger.LedgerSeedHooks;
import app.mizan.platform.party.NewBankAccount;
import app.mizan.platform.party.Parties;
import app.mizan.platform.party.Party;
import app.mizan.platform.party.PayeeBankAccounts;
import app.mizan.platform.security.ConditionalOnDemoMode;
import app.mizan.platform.webhooks.ConnectorKind;
import app.mizan.platform.webhooks.ConnectorView;
import app.mizan.platform.webhooks.Connectors;
import app.mizan.platform.webhooks.WebhookIntake;
import app.mizan.seed.generator.GeneratedWorld;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
 * R2a's seed steps (docs/spec/r2a.md 9, r2-integration 8.1): after the R1 steps, the "going-live" tenant gains Books
 * mode, the payees' bank accounts, the R2a money accounts, November's supplier bills (from the ETA mock), the two
 * employee claims, the first payment run (released 30 Nov), the own riders' cash, Youssef's advance, the webhook refund
 * and Nile's balance report, all through the real HTTP API as the named personas on their business dates
 * ({@link SeedHttp}). Deviations (integrator decisions D-S1..D-S6) are listed in docs/spec/r2-contracts-notes.md.
 */
@Component
@ConditionalOnDemoMode
class R2aSeedSteps extends SeedSteps {

    private static final Logger log = LoggerFactory.getLogger(R2aSeedSteps.class);
    static final ZoneId CAIRO = ZoneId.of("Africa/Cairo");
    static final UUID T = SeedIds.TENANT;
    static final UUID EG01 = SeedIds.EG01;

    private final SeedWorld world;
    private final PayeeBankAccounts payees;
    private final MoneyAccounts moneyAccounts;

    private final BankingSeedApi bankingSeed;

    private final LedgerSeedHooks ledgerHooks;

    R2aSeedSteps(SeedHttp http, SeedWorld world, JdbcClient jdbc, JsonMapper json, PayeeBankAccounts payees,
            MoneyAccounts moneyAccounts, IntakeApi intake, Parties parties, Connectors connectors,
            WebhookIntake webhooks, BankingSeedApi bankingSeed, LedgerSeedHooks ledgerHooks) {
        super(http, jdbc, json, intake, parties, connectors, webhooks);
        this.bankingSeed = bankingSeed;
        this.ledgerHooks = ledgerHooks;
        this.world = world;
        this.payees = payees;
        this.moneyAccounts = moneyAccounts;
    }

    private final ObjectNode labels = JsonMapper.builder().build().createObjectNode();

    void run(Hooks hooks) {
        this.h = hooks;
        long t0 = System.nanoTime();
        books();
        bankAccounts();
        moneyAccountsAndRules();
        templatesAndContracts();
        novemberBills();
        claims();
        firstRun();
        decemberBills();
        ownRiders();
        advance();
        refund();
        balanceReport();
        payroll();
        samples();
        log.info("R2a seed steps done in {} ms", (System.nanoTime() - t0) / 1_000_000);
    }

    // --- 9.2: Books mode, bank accounts, money accounts ----------------------------------------------------------

    private void books() {
        JsonNode entity = as("admin", d(11, 1)).get("/api/entities/current");
        String version = entity.has("_etag") ? entity.get("_etag").asString() : entity.path("version").asString();
        as("admin", d(11, 1)).put("/api/entities/" + EG01 + "/settings", o("mode", "BOOKS"), version);
        // the warehouse rent rule becomes CODED (r2a 9.2 and O1)
        h.inSeed(() -> bankingSeed.installSeed(EG01, SeedIds.CUT_OVER));
    }

    private void bankAccounts() {
        String[][] accounts = {
                {"DELTA-PKG", "Nile Valley Bank (fictional)", "NVLBEGCA", "EG430093001110000000311200451"},
                {"CAIRO-PRINT", "Nile Valley Bank (fictional)", "NVLBEGCA", "EG960093002410000000311300562"},
                {"GIZA-LAB", "Pyramid Commercial Bank (fictional)", "PYCBEGCA", "EG210092001210000000311500784"},
                {"MAADI-OFFICE", "Nile Valley Bank (fictional)", "NVLBEGCA", "EG660093003010000000311600895"},
                {"EMP-YKAMEL", "Delta Trust Bank (fictional)", "DTRBEGCA", "EG950091000330000000000000808"},
                {"EMP-SADEL", "Delta Trust Bank (fictional)", "DTRBEGCA", "EG140091000330000000000000811"}};
        for (String[] a : accounts) {
            UUID party = partyId(a[0]);
            String holder = h.inSeed(() -> parties.findByCode(a[0]).map(Party::nameEn).orElseThrow());
            h.inSeed(() -> payees.importOpening(party, new NewBankAccount("EGP", a[1], a[2], holder, a[3]),
                    d(11, 1)));
        }
    }

    private void moneyAccountsAndRules() {
        h.inSeed(() -> {
            ledgerHooks.addAccountLike(EG01, "1140", "Cash box, head office", "خزينة المركز الرئيسي", "1120");
            ledgerHooks.addAccountLike(EG01, "2160", "Company card payable", "مستحقات البطاقة الائتمانية", "2130");
            return null;
        });
        h.inSeed(() -> {
            Map<String, MoneyAccountView> byCode = new LinkedHashMap<>();
            moneyAccounts.list(EG01).forEach(m -> byCode.put(m.code(), m));
            MoneyAccountView dtb = byCode.get("DTB-EGP");
            MoneyAccountView pcb = byCode.get("PCB-EGP");
            moneyAccounts.upsert(dtb.id(), setup(dtb, "EG150091000100000001002003004", "DTRBEGCA", "PAIN_001",
                    2_500_000L, 100241L), dtb.version(), null);
            moneyAccounts.upsert(pcb.id(), setup(pcb, "EG270092000100010023344556601", "PYCBEGCA", "BANK_CSV",
                    5_000_000L, null), pcb.version(), null);
            if (!byCode.containsKey("CASH-HO")) {
                moneyAccounts.upsert(app.mizan.platform.ids.Ids.newId(), new MoneyAccountSetup(EG01, "CASH-HO",
                        MoneyAccountKind.CASH_BOX, "Head office cash box / خزينة المركز الرئيسي", null, null, "EGP",
                        null, ledgerAccount("1140"), 0L, d(12, 1), null, null, null, 0L, null, userId("treasurer"),
                        null, null), null, null);
            }
            return null;
        });
        // BATCH-FEE (r2a 9.2): the batch transfer fee of a released run is a bank charge
        UUID dtb = h.inSeed(() -> moneyAccounts.list(EG01).stream().filter(m -> m.code().equals("DTB-EGP"))
                .findFirst().orElseThrow().id());
        JsonNode rule = as("finance_manager", d(11, 1)).post("/api/bank-rules", o("code", "BATCH-FEE",
                "name", "Batch transfer fee", "priority", 12, "direction", "OUT", "narrationAny",
                List.of("batch transfer fee"), "category", "BANK_CHARGES"));
        as("finance_manager", d(11, 1)).post("/api/bank-rules/" + rule.get("id").asString() + "/activate", null,
                rule.path("version").asString(rule.has("_etag") ? rule.get("_etag").asString() : "1"));
        log.debug("BATCH-FEE rule on all accounts (DTB {})", dtb);
    }

    private static MoneyAccountSetup setup(MoneyAccountView m, String iban, String bic, String format, Long floor,
            Long firstCheque) {
        return new MoneyAccountSetup(m.entityId(), m.code(), m.kind(), m.name(), m.bankPartyId(), m.bankName(),
                m.currency(), m.accountRef(), m.ledgerAccountId(), m.openingBalanceMinor(), m.openingDate(), iban, bic,
                format, floor, firstCheque, null, null, null);
    }

    private void templatesAndContracts() {
        h.inSeed(() -> {
            install("OWN_RIDERS_CSV", StatementKind.REMITTANCE, "OWN-RIDERS", "seed/r2a/own-riders-template.json",
                    "own-riders-2026-12-01.csv",
                    ownRidersCsv(List.of()));
            install("NILE_BALANCE_CSV", StatementKind.BALANCE_REPORT, "NILE", "seed/r2a/nile-balance-template.json",
                    "nile-balance-report-2026-11-30.csv",
                    "awb,order_number,status,pending_cod\nNE0000000000,SB0000,DELIVERED,1.00\n"
                            .getBytes(StandardCharsets.UTF_8));
            return null;
        });
        UUID ownRiders = partyId("OWN-RIDERS");
        // r2a 9.2: Nile's shape with an empty rate card, no fees and tolerance 0
        ObjectNode terms;
        try (var in = R2aSeedSteps.class.getClassLoader().getResourceAsStream("seed/contracts/NILE.json")) {
            terms = (ObjectNode) json.readTree(in);
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
        terms.putArray("rateCard");
        terms.put("extraKgMinor", 0).put("returnFeeMinor", 0).put("settleToMoneyAccountCode", "CASH-HO");
        terms.putObject("codFee").put("rateBp", 0).put("minMinor", 0).put("maxMinor", 0);
        terms.putObject("refusalFee").put("merchantMinor", 0).put("customerMinor", 0);
        terms.putObject("tolerance").put("minor", 0).put("bp", 0);
        as("finance_manager", d(11, 1)).put("/api/providers/" + ownRiders + "/contract",
                o("kind", "OWN_RIDERS", "effectiveFrom", "2026-11-01", "terms", terms,
                        "reason", "Own riders settle cash into the head office cash box"), "0");
    }

    // --- 9.4: November bills, claims and the first run ---------------------------------------------------------

    private void novemberBills() {
        as("accountant", d(12, 1)).post("/api/e-invoices", o("action", "SYNC", "direction", "RECEIVED",
                "from", "2026-11-02", "to", "2026-12-01"));
        h.drain();
        Object[][] bills = {{"DP-INV-2026-1069", d(11, 4)}, {"CPH-2026-0902", d(11, 6)},
                {"DP-INV-2026-1102", d(11, 11)}, {"GTL-2026-311", d(11, 18)}, {"CPH-2026-0950", d(11, 20)},
                {"DP-INV-2026-1140", d(11, 22)}};
        for (Object[] b : bills) {
            submitAndApprove((String) b[0], (LocalDate) b[1], (LocalDate) b[1]);
        }
        // MOS-77901 waits at level 1 since 24 Nov (R2A-ESC-1)
        submit("MOS-77901", d(11, 24));
    }

    private JsonNode submit(String vendorInvoiceNumber, LocalDate on) {
        JsonNode bill = bill(vendorInvoiceNumber);
        String id = bill.get("id").asString();
        boolean uncoded = false;
        ArrayNode lines = json.createArrayNode();
        for (JsonNode l : bill.path("lines")) {
            ObjectNode line = json.createObjectNode();
            for (String f : List.of("accountId", "costCenter", "costComponent", "description", "expenseCategory",
                    "itemCode", "lineNo", "netMinor", "quantity", "receiptDocumentId", "sku", "taxCode",
                    "unitPriceMinor", "vatMinor", "vatTreatment")) {
                if (l.hasNonNull(f)) {
                    line.set(f, l.get(f));
                }
            }
            if (l.path("accountId").isNull() || l.path("accountId").isMissingNode()) {
                uncoded = true;
                line.set("accountId", l.get("suggestedAccountId"));
            }
            lines.add(line);
        }
        String version = bill.has("_etag") ? bill.get("_etag").asString() : bill.path("version").asString();
        if (uncoded) {
            ObjectNode body = json.createObjectNode();
            for (String f : List.of("kind", "partyId", "vendorInvoiceNumber", "billDate", "receivedOn", "dueDate",
                    "currency", "category", "description", "relatedBillId", "advancePaymentId")) {
                if (bill.hasNonNull(f) && !bill.get(f).asString("").isEmpty()) {
                    body.set(f, bill.get(f));
                }
            }
            body.set("lines", lines);
            JsonNode updated = as("accountant", on).multipartPut("/api/bills/" + id, body, "command", List.of(), version);
            version = updated.has("_etag") ? updated.get("_etag").asString() : updated.path("version").asString();
        }
        return as("accountant", on).post("/api/bills/" + id + "/transitions", o("to", "SUBMITTED"), version);
    }

    private void submitAndApprove(String vendorInvoiceNumber, LocalDate submittedOn, LocalDate approvedOn) {
        JsonNode submitted = submit(vendorInvoiceNumber, submittedOn);
        approve("BILL", submitted.get("id").asString(), "finance_manager", approvedOn, false, null);
    }

    private SeedHttp.Part jpeg(String name, String text) {
        return new SeedHttp.Part("receipt" + name.hashCode(), name, "image/jpeg", SeedFiles.receipt(text, false));
    }

    private void claims() {
        claim("employee", d(11, 12), "owner", null, List.of(
                new Object[] {198000L, "MARKETING", "Photo-shoot props", "props-1980.jpg"},
                new Object[] {37000L, "TRAVEL", "Taxi to the studio", "taxi-370.jpg"}));
        claim("employee2", d(11, 19), null, "employee", List.<Object[]>of(
                new Object[] {42000L, "TRAVEL", "Ride-hailing to the supplier", "ride-420.jpg"}));
    }

    private void claim(String persona, LocalDate on, String backOfficeManager, String portalManager,
            List<Object[]> lines) {
        ArrayNode commandLines = json.createArrayNode();
        List<SeedHttp.Part> parts = new ArrayList<>();
        for (Object[] l : lines) {
            String part = "receipt" + parts.size();
            commandLines.add(o("amountMinor", l[0], "expenseCategory", l[1], "description", l[2],
                    "spentOn", on.toString(), "receiptPart", part));
            parts.add(new SeedHttp.Part(part, (String) l[3], "image/jpeg", SeedFiles.receipt((String) l[2], false)));
        }
        JsonNode result = as(persona, on).multipart("/api/portal/requests", o("kind", "CLAIM",
                "description", "Expenses " + on, "lines", commandLines), "command", parts);
        String id = result.get("id").asString();
        if (backOfficeManager != null) {
            approve("EXPENSE_CLAIM", id, backOfficeManager, on, false, null);
        } else {
            approve("EXPENSE_CLAIM", id, portalManager, on, false, null);
        }
        approve("EXPENSE_CLAIM", id, "finance_manager", on, false, null);
    }

    private String firstRunNumber;

    private void firstRun() {
        UUID dtb = moneyAccountId("DTB-EGP");
        LocalDate on = d(11, 30);
        UUID runId = app.mizan.platform.ids.Ids.newId();
        JsonNode run = as("accountant", on).header("If-None-Match", "*").put("/api/payment-runs/" + runId,
                o("moneyAccountId", dtb.toString(), "valueDate", "2026-12-01", "horizonBusinessDays", 5), null);
        firstRunNumber = run.path("number").asString();
        run = transition(runId, "accountant", on, o("to", "SUBMITTED"), run, false);
        approve("PAYMENT_RUN", runId.toString(), "finance_manager", on, false, null);
        run = as("treasurer", on).get("/api/payment-runs/" + runId);
        run = transition(runId, "treasurer", on, o("to", "FILE_GENERATED"), run, true);
        run = transition(runId, "treasurer", on, o("to", "RELEASED", "fileSha256",
                run.path("currentFileSha256").asString()), run, true);
        labels.put("firstRunTotalMinor", run.path("totalMinor").asLong());
        labels.put("firstRunNumber", firstRunNumber);
        log.info("R2a seed: {} released, total {}", firstRunNumber, run.path("totalMinor").asLong());
    }

    private JsonNode transition(UUID runId, String persona, LocalDate on, ObjectNode body, JsonNode current,
            boolean stepUp) {
        SeedHttp.As who = as(persona, on);
        if (stepUp) {
            who.steppedUp();
        }
        String version = current.has("_etag") ? current.get("_etag").asString() : current.path("version").asString();
        who.post("/api/payment-runs/" + runId + "/transitions", body, version);
        h.drain();
        h.settle();
        return as(persona, on).get("/api/payment-runs/" + runId);
    }

    private UUID moneyAccountId(String code) {
        return h.inSeed(() -> moneyAccounts.list(EG01).stream().filter(m -> m.code().equals(code)).findFirst()
                .orElseThrow().id());
    }

    private void decemberBills() {
        submitAndApprove("MOS-77812", d(11, 30), d(12, 1));
        submitAndApprove("CPH-2026-0981", d(12, 1), d(12, 1));
        JsonNode agw = submit("AGW-INV-5521", d(12, 1));
        approve("BILL", agw.get("id").asString(), "finance_manager", d(12, 1), false, null);
    }

    // --- own riders, the advance, the refund ---------------------------------------------------------------------

    private record Rider(int number, String awb, String sku, int qty, long unitMinor) {
    }

    /** r2a 9.4: twelve COD orders #SB8435-#SB8446 whose manifest totals 11,480.00 (11 x 950.00 + 1,030.00). */
    private List<Rider> riders() {
        List<GeneratedWorld.Product> products = world.world().products();
        List<Rider> out = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            GeneratedWorld.Product p = products.get(i % products.size());
            out.add(new Rider(8435 + i, String.format("OR%07d", 8435 + i), p.sku(), 1, i == 11 ? 103_000L : 95_000L));
        }
        return out;
    }

    private void ownRiders() {
        Map<String, UUID> byKind = new LinkedHashMap<>();
        for (ConnectorView c : h.inSeed(connectors::list)) {
            if (c.code().equals(SeedIds.STORE_CONNECTOR) || c.code().equals(SeedIds.COURIER_CONNECTOR)) {
                byKind.put(c.kind().name(), c.id());
            }
        }
        UUID store = byKind.get(ConnectorKind.SHOPIFY_MOCK.name());
        UUID courier = byKind.get(ConnectorKind.COURIER_FEED_MOCK.name());
        List<Rider> riders = riders();
        for (Rider r : riders) {
            LocalDateTime at = LocalDateTime.of(2026, 11, r.number() % 2 == 0 ? 29 : 30, 10, 0).plusMinutes(r.number() % 50);
            long orderId = 7_700_000_000L + r.number();
            ObjectNode order = SeedFiles.shopifyOrder(json, orderId, r.number(), at, r.sku(), r.qty(),
                    r.unitMinor());
            deliver(store, "orders/create", "r2a|order|" + r.number(), order);
            ObjectNode fulfillment = json.createObjectNode();
            fulfillment.put("id", orderId * 10 + 1).put("order_id", orderId).put("name", "#SB" + r.number() + ".1")
                    .put("status", "success").put("created_at", SeedFiles.cairo(d(11, 30).atTime(9, 0)))
                    .put("service", "manual").put("tracking_company", "Sahra Riders")
                    .put("tracking_number", r.awb());
            fulfillment.putArray("tracking_numbers").add(r.awb());
            fulfillment.putNull("shipment_status");
            fulfillment.putArray("line_items").addObject().put("id", orderId * 100 + 1).put("sku", r.sku())
                    .put("quantity", r.qty());
            deliver(store, "fulfillments/create", "r2a|fulfil|" + r.number(), fulfillment);
            String[][] timeline = {{"PICKED_UP", "2026-11-30T09:30"}, {"OUT_FOR_DELIVERY", "2026-12-01T09:00"},
                    {"DELIVERED", "2026-12-01T1" + (r.number() % 8) + ":15"}};
            for (int s = 0; s < timeline.length; s++) {
                boolean last = s == timeline.length - 1;
                ObjectNode b = json.createObjectNode();
                b.put("awb", r.awb()).put("provider", "OWN-RIDERS").put("carrier", "OWN-RIDERS").put("kind", "FORWARD")
                        .put("sequence", s + 1).put("status", timeline[s][0])
                        .put("occurredAt", SeedFiles.cairo(LocalDateTime.parse(timeline[s][1])));
                b.putObject("order").put("id", orderId).put("name", "#SB" + r.number());
                b.putObject("destination").put("governorate", "Cairo").put("city", "Cairo").put("zone", "CAIRO");
                b.put("declaredWeightGrams", 500).put("currency", "EGP").put("codAmountMinor", r.unitMinor() * r.qty());
                if (last) {
                    b.put("collectedCodMinor", r.unitMinor() * r.qty()).put("refusalFeeCollectedMinor", 0);
                } else {
                    b.putNull("collectedCodMinor").putNull("refusalFeeCollectedMinor");
                }
                b.putNull("returnReason");
                ObjectNode line = b.putArray("lines").addObject().put("sku", r.sku()).put("quantity", r.qty());
                if (last) {
                    line.put("deliveredQuantity", r.qty());
                } else {
                    line.putNull("deliveredQuantity");
                }
                b.putArray("returnedLines");
                b.putNull("relatedAwb");
                deliver(courier, "shipments/status", "r2a|status|" + r.awb() + "#" + (s + 1), b);
            }
        }
        h.drain();
        h.settle();
        byte[] manifest = ownRidersCsv(riders);
        h.upload("own-riders-2026-12-01.csv", "text/csv", manifest, StatementKind.REMITTANCE, partyId("OWN-RIDERS"));
        h.settle();
        h.storeSample("own-riders-2026-12-01.csv", "text/csv", manifest, "Own riders' cash manifest of 1 Dec",
                "-");
        long cash = cashBox();
        if (cash != 1_148_000L) {
            throw new IllegalStateException("The cash box holds " + cash + " after the own riders' manifest, expected "
                    + "1148000 (r2a 9.4)");
        }
    }

    static byte[] ownRidersCsv(List<Rider> riders) {
        StringBuilder sb = new StringBuilder("rider,awb,order_number,cod_collected,net_handed_in,handed_in_at\n");
        if (riders.isEmpty()) {
            sb.append("Karim,OR0000001,SB0001,100.00,100.00,2026-12-01\nTOTAL,,,100.00,100.00,\n");
        }
        for (Rider r : riders) {
            sb.append(r.number() % 2 == 0 ? "Karim" : "Mostafa").append(',').append(r.awb()).append(",SB")
                    .append(r.number()).append(',').append(SeedFiles.money(r.unitMinor() * r.qty()))
                    .append(',').append(SeedFiles.money(r.unitMinor() * r.qty())).append(",2026-12-01\n");
        }
        if (!riders.isEmpty()) {
            String total = SeedFiles.money(riders.stream().mapToLong(r -> r.unitMinor() * r.qty()).sum());
            sb.append("TOTAL,,,").append(total).append(',').append(total).append(",\n");
        }
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    private long cashBox() {
        UUID id = moneyAccountId("CASH-HO");
        return h.inSeed(() -> moneyAccounts.details(id).map(MoneyAccountDetails::cashBalanceMinor).orElse(0L));
    }

    private void advance() {
        LocalDate on = d(12, 1);
        JsonNode result = as("employee", on).multipart("/api/portal/requests", o("kind", "ADVANCE",
                "purpose", "Product photo shoot - January catalogue", "amountMinor", 300_000, "currency", "EGP",
                "neededBy", "2026-12-01"), "command", List.of());
        String id = result.get("id").asString();
        approve("ADVANCE", id, "owner", on, false, null);
        approve("ADVANCE", id, "finance_manager", on, false, null);
        JsonNode payment = as("treasurer", on).get("/api/payments/" + id);
        as("treasurer", on).steppedUp().post("/api/payments/" + id + "/events", o("type", "PAID_CASH", "occurredOn",
                on.toString(), "moneyAccountId", moneyAccountId("CASH-HO").toString()), payment.get("_etag").asString());
        h.settle();
        long cash = cashBox();
        if (cash != 848_000L) {
            throw new IllegalStateException("The cash box holds " + cash + " after Youssef's advance, expected 848000");
        }
    }

    private void refund() {
        GeneratedWorld w = world.world();
        java.util.Set<String> planted = new java.util.HashSet<>();
        for (GeneratedWorld.PlantedCase c : w.planted()) {
            if (c.awb() != null) {
                planted.add(c.awb());
            }
            c.facts().values().forEach(v -> planted.add(String.valueOf(v)));
        }
        Map<Long, List<GeneratedWorld.Shipment>> byOrder = new LinkedHashMap<>();
        w.shipments().forEach(s -> byOrder.computeIfAbsent(s.orderId(), k -> new ArrayList<>()).add(s));
        GeneratedWorld.Order chosen = w.orders().stream()
                .filter(o -> !o.referenceOnly() && o.cancelledAt() == null && "NILE".equals(o.providerCode()))
                .filter(o -> o.lines().size() == 1 && o.lines().getFirst().qty() == 1
                        && o.lines().getFirst().grossMinor() >= 70_000 && o.lines().getFirst().grossMinor() <= 150_000)
                .filter(o -> !planted.contains(o.reference()) && !planted.contains(o.name()))
                .filter(o -> {
                    List<GeneratedWorld.Shipment> ships = byOrder.getOrDefault(o.id(), List.of());
                    return ships.size() == 1 && ships.getFirst().kind().equals("FORWARD")
                            && ships.getFirst().status().equals("DELIVERED") && !planted.contains(ships.getFirst().awb())
                            && ships.getFirst().finalAt() != null
                            && !ships.getFirst().finalAt().toLocalDate().isBefore(d(11, 16))
                            && !ships.getFirst().finalAt().toLocalDate().isAfter(d(11, 20));
                })
                .min(Comparator.comparingInt(GeneratedWorld.Order::number))
                .orElseThrow(() -> new IllegalStateException("No order qualifies for the R2a refund (r2a 9.5)"));
        UUID store = h.inSeed(connectors::list).stream().filter(c -> c.code().equals(SeedIds.STORE_CONNECTOR))
                .findFirst().orElseThrow().id();
        ObjectNode body = json.createObjectNode();
        body.put("id", 9_900_000_000L + chosen.number()).put("order_id", chosen.id())
                .put("created_at", SeedFiles.cairo(LocalDateTime.of(2026, 11, 30, 12, 5)))
                .put("note", "Returned on 29 November: changed mind");
        body.putArray("refund_line_items").addObject().put("line_item_id", chosen.lines().getFirst().id())
                .put("quantity", 1).put("restock_type", "return");
        body.putObject("shipping").put("amount", "0.00");
        body.putArray("transactions");
        deliver(store, "refunds/create", "r2a|refund|" + chosen.number(), body);
        h.settle();
        labels.putObject("tour").putObject("refund").put("orderNumber", chosen.reference())
                .put("grossMinor", chosen.lines().getFirst().grossMinor());
    }

    // --- Nile's balance report (R2A-TIE-1, R2A-TIE-2) ------------------------------------------------------------

    private void balanceReport() {
        UUID nile = partyId("NILE");
        List<Map<String, Object>> book = h.inSeed(() -> jdbc.sql("""
                        select b.awb, b.order_number, b.book_minor,
                               (select max(s.delivered_on)::text || b.awb from commerce.v_shipment s where s.id = b.shipment_id)
                                   as delivered_at
                        from reporting.fn_courier_book_by_awb(:e, :p, date '2026-11-30') b
                        order by b.awb
                        """).param("e", EG01).param("p", nile).query().listOfRows());
        if (book.isEmpty()) {
            throw new IllegalStateException("Nile has no cash at courier on 30 Nov");
        }
        Map<String, Object> late = book.stream().filter(r -> r.get("delivered_at") != null)
                .max(Comparator.comparing(r -> r.get("delivered_at").toString())).orElse(book.getLast());
        StringBuilder csv = new StringBuilder("awb,order_number,status,pending_cod\n");
        long reported = 0;
        long books = 0;
        for (Map<String, Object> r : book) {
            long minor = ((Number) r.get("book_minor")).longValue();
            books += minor;
            if (r == late) {
                continue;
            }
            String order = String.valueOf(r.get("order_number"));
            if (order.contains("SB8196")) {
                minor = minor - 20_000;
            }
            reported += minor;
            csv.append(r.get("awb")).append(',').append(order.replace("#", "")).append(",DELIVERED,")
                    .append(SeedFiles.money(minor)).append('\n');
        }
        byte[] bytes = csv.toString().getBytes(StandardCharsets.UTF_8);
        h.upload("nile-balance-report-2026-11-30.csv", "text/csv", bytes, StatementKind.BALANCE_REPORT, nile);
        ObjectNode tie = ((ObjectNode) labels.path("tour")).putObject("balanceTieout").putObject("NILE");
        tie.put("differenceMinor", reported - books);
        tie.put("lateAwb", String.valueOf(late.get("awb")));
        tie.put("lateCodMinor", ((Number) late.get("book_minor")).longValue());
    }

    // --- payroll of November (r2a 9.4) ----------------------------------------------------------------------------

    private void payroll() {
        byte[] csv = """
                cost_center,headcount,gross,employee_si,employer_si,salary_tax,net
                OPS,9,54000.00,5940.00,10125.00,3250.00,44810.00
                MKT,7,48000.00,5280.00,9000.00,4100.00,38620.00
                FIN,6,62000.00,6820.00,11625.00,5900.00,49280.00
                CS,5,28000.00,3080.00,5250.00,900.00,24020.00
                """.getBytes(StandardCharsets.UTF_8);
        h.inSeed(() -> {
            install("PAYROLL_CSV", StatementKind.PAYROLL, null, "seed/r2a/payroll-template.json",
                    "payroll-2026-11.csv", csv);
            return null;
        });
        h.upload("payroll-2026-11.csv", "text/csv", csv, StatementKind.PAYROLL, null);
        h.settle();
    }

    // --- tour samples and labels ---------------------------------------------------------------------------------

    private void samples() {
        h.storeSample("ride-185.jpg", "image/jpeg", SeedFiles.receipt("Ride 185.00", true),
                "Salma's ride receipt (carries Exif GPS)", "7");
        h.storeSample("giftwrap-940.jpg", "image/jpeg", SeedFiles.receipt("Gift wrap 940.00", true),
                "Salma's gift-wrap receipt (carries Exif GPS)", "7");
        h.storeSample("cairo-print-bank-letter.pdf", "application/pdf", SeedFiles.bankLetter(),
                "Cairo Print House's bank letter (fictional)", "4");
        GeneratedWorld.BankStatement novDtb = world.world().bankStatements().stream()
                .filter(b -> b.moneyAccountCode().equals("DTB-EGP")).findFirst().orElseThrow();
        long run1 = labels.path("firstRunTotalMinor").asLong();
        List<GeneratedWorld.BankLine> lines = new ArrayList<>();
        long balance = novDtb.closingMinor();
        Object[][] planned = {
                {d(12, 1), "PAYMENT RUN " + firstRunNumber, firstRunNumber, -run1},
                {d(12, 2), "PAYMENT RUN RUN-EG01-2026-000002", "RUN-EG01-2026-000002", -2_994_500L},
                {d(12, 2), "BATCH TRANSFER FEE", null, -1_000L}};
        for (Object[] p : planned) {
            balance += (Long) p[3];
            lines.add(new GeneratedWorld.BankLine(lines.size() + 1, (LocalDate) p[0], (LocalDate) p[0], (String) p[1],
                    (String) p[2], (Long) p[3], balance, "OTHER", List.of(), null));
        }
        GeneratedWorld.BankStatement dec = new GeneratedWorld.BankStatement("DTB-EGP", "1120",
                novDtb.bankNameEn(), novDtb.bankNameAr(), novDtb.accountNumber(), "DTB-2026-12-02", "MT940",
                "dtb-statement-2026-12-02.mt940", "TOUR_SAMPLE", d(12, 1), d(12, 2), d(11, 30),
                novDtb.closingMinor(), balance, lines);
        h.storeSample("dtb-statement-2026-12-02.mt940", "text/plain",
                app.mizan.seed.generator.StatementWriters.mt940(dec),
                "Delta Trust Bank's statement of 1-2 Dec (both payment runs and the batch fee)", "6");
        ObjectNode tour = (ObjectNode) labels.path("tour");
        tour.putObject("bankChange").put("iban", "EG780092004520000000311300562");
        labels.put("dtbOpeningMinor", novDtb.closingMinor());
        h.storeSample("labels-r2a.json", "application/json", json.writerWithDefaultPrettyPrinter()
                .writeValueAsBytes(labels), "R2a ground truth (r2a 9.6)", "-");
    }
}
