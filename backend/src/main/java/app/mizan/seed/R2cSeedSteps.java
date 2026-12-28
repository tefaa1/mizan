package app.mizan.seed;

import app.mizan.banking.MoneyAccountKind;
import app.mizan.banking.MoneyAccountSetup;
import app.mizan.banking.MoneyAccounts;
import app.mizan.commerce.ProductCatalog;
import app.mizan.commerce.ProductCostEntry;
import app.mizan.commerce.ProductCostSource;
import app.mizan.intake.IntakeApi;
import app.mizan.intake.StatementKind;
import app.mizan.ledger.FxRates;
import app.mizan.ledger.LedgerSetup;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.jobs.JobQueue;
import app.mizan.platform.party.Parties;
import app.mizan.platform.security.ConditionalOnDemoMode;
import app.mizan.platform.webhooks.Connectors;
import app.mizan.platform.webhooks.WebhookIntake;
import app.mizan.postingrules.PostingRulesets;
import app.mizan.profitability.ProfitabilityJobs;
import app.mizan.profitability.RebuildMargins;
import app.mizan.tax.TaxSetup;
import app.mizan.treasury.EvaluateAccuracy;
import app.mizan.treasury.ForecastRuns;
import app.mizan.treasury.TreasuryJobs;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * R2c's seed steps (docs/spec/r2c.md 9.3-9.6): SA01 goes live and sells through the Salla-shaped store, EG01's card
 * orders settle through Kemet Pay and its Souqly weeks arrive; then the consignment bills, ad spend, stock counts, FX
 * rates, margins and forecasts. The data is {@link R2cWorld}; everything goes through the real services. Reduced
 * volumes and the other deviations: docs/spec/r2-contracts-notes.md, D-S15.
 */
@Component
@ConditionalOnDemoMode
class R2cSeedSteps extends SeedSteps {

    private static final Logger log = LoggerFactory.getLogger(R2cSeedSteps.class);
    static final String CONSIGNMENT = "CN-SA-2026-007";
    private static final UUID SA01 = SeedIds.SA01;
    private static final UUID EG01 = SeedIds.EG01;

    private final MoneyAccounts moneyAccounts;
    private final LedgerSetup ledgerSetup;
    private final TaxSetup taxSetup;
    private final PostingRulesets rulesets;
    private final ProductCatalog catalog;
    private final FxRates rates;
    private final ForecastRuns forecasts;
    private final JobQueue jobs;

    R2cSeedSteps(SeedHttp http, JdbcClient jdbc, JsonMapper json, IntakeApi intake, Parties parties,
            Connectors connectors, WebhookIntake webhooks, MoneyAccounts moneyAccounts, LedgerSetup ledgerSetup,
            TaxSetup taxSetup, PostingRulesets rulesets, ProductCatalog catalog, FxRates rates,
            ForecastRuns forecasts, JobQueue jobs) {
        super(http, jdbc, json, intake, parties, connectors, webhooks);
        this.moneyAccounts = moneyAccounts;
        this.ledgerSetup = ledgerSetup;
        this.taxSetup = taxSetup;
        this.rulesets = rulesets;
        this.catalog = catalog;
        this.rates = rates;
        this.forecasts = forecasts;
        this.jobs = jobs;
        this.primaryEntity = false;
    }

    private R2cWorld w;

    void run(Hooks hooks) {
        this.h = hooks;
        long t0 = System.nanoTime();
        this.w = new R2cWorld();
        setup();
        goLive();
        sallaOrders();
        cardOrders();
        log.info("R2c seed: orders in after {} ms", (System.nanoTime() - t0) / 1_000_000);
        for (R2cWorld.File f : w.uploads) {
            upload(f);
        }
        h.settle();
        log.info("R2c seed: statements in after {} ms", (System.nanoTime() - t0) / 1_000_000);
        finish(hooks);
    }

    /** The steps after the statements (a stage of its own during development). */
    void finish(Hooks hooks) {
        this.h = hooks;
        long t0 = System.nanoTime();
        this.w = new R2cWorld();
        bills();
        marginsAndForecasts();
        samples();
        log.info("R2c seed steps done in {} ms", (System.nanoTime() - t0) / 1_000_000);
    }

    private void at(UUID entityId) {
        this.entity = entityId;
    }

    // --- 9.3 step 1: SA01's books, money accounts, contracts, templates, rates -----------------------------------

    private void setup() {
        h.inSeed(() -> {
            ledgerSetup.installEntity(SA01);
            taxSetup.installCountryPack("KSA");
            rulesets.installSystemRulesets(SA01);
            catalog.recordCosts(SA01, w.skus.stream().map(s -> new ProductCostEntry(s.sku(),
                    LocalDate.of(2026, 1, 1), s.cost(), "SAR", ProductCostSource.SEED, "seed/r2c")).toList());
            R2cWorld.rates().forEach((day, rate) -> rates.record(day, "SAR", "EGP", rate, "FX_MOCK"));
            return null;
        });
        bankAccount(SA01, "NNB-SAR", "NNB", "Najd National Bank current account", "SAR", "1110",
                R2cWorld.NNB_OPENING, SeedIds.SA01_CUT_OVER);
        bankAccount(EG01, "ALX-EGP", "ALX", "Alexandria Merchant Bank current account", "EGP", "1130", 0,
                d(11, 2));
        templates();
        at(SA01);
        contract("SALLA", "PLATFORM_WALLET", "2026-09-01", t -> {
            t.put("currency", "SAR").put("vatRateBp", 1500).put("extraKgMinor", 300).put("returnLabel",
                    "OUTBOUND_ZONE_RATE").put("carrierHandOverLagBd", 2);
            ObjectNode zones = t.putObject("zones");
            zones.putArray("RIYADH").add("Riyadh");
            zones.putArray("WESTERN").add("Makkah").add("Madinah");
            zones.putArray("EASTERN").add("Eastern Province");
            zones.putArray("OTHER").add("Asir").add("Tabuk").add("Hail");
            ArrayNode labels = t.putArray("labelRates");
            for (String zone : List.of("RIYADH", "WESTERN", "EASTERN", "OTHER")) {
                labels.addObject().put("zone", zone).put("maxGrams", 1000)
                        .put("amountMinor", R2cWorld.labelMinor(zone));
            }
            ((ObjectNode) t.get("codFee")).put("flatMinor", 500);
            t.putObject("paymentFee").put("bp", 220).put("flatMinor", 100);
            t.putObject("lag").put("expectedBd", 2).put("graceBd", 1);
            ObjectNode payout = t.putObject("payout").put("cadence", "TWICE_WEEKLY").put("cycle", "PER_STATEMENT")
                    .put("minimumMinor", 10_000).put("remitsTo", "NNB-SAR");
            payout.putArray("days").add("SUN").add("WED");
        });
        at(EG01);
        contract("KEMETPAY", "GATEWAY", "2026-11-01", t -> {
            t.putObject("captureFee").put("bp", 275).put("flatMinor", 250);
            t.putObject("refundFee").put("bp", 0).put("flatMinor", 0);
            t.put("chargebackFeeMinor", 15_000);
            t.putObject("tolerance").put("minor", 100).put("bp", 0);
            t.putObject("payout").put("cadence", "WEEKLY").put("cycle", "WEEKLY").put("cycleEndDay", "SAT")
                    .put("payoutDay", "TUE").put("minimumMinor", 0).put("remitsTo", "ALX-EGP");
        });
        contract("SOUQLY", "MARKETPLACE", "2026-11-01", t -> {
            t.put("referralBp", 1000).put("fulfilmentPerItemMinor", 1200).put("pricesIncludeVat", true);
            t.putObject("reserve").put("bp", 500).put("holdWeeks", 3);
            t.putObject("payout").put("cadence", "WEEKLY").put("cycle", "WEEKLY").put("cycleEndDay", "SAT")
                    .put("statementOffsetDays", 3).put("payoutOffsetDays", 5).put("minimumMinor", 0)
                    .put("remitsTo", "ALX-EGP");
        });
    }

    private void bankAccount(UUID entityId, String code, String bank, String name, String currency, String account,
            long opening, LocalDate from) {
        at(entityId);
        UUID ledgerAccount = ledgerAccount(account);
        UUID party = partyId(bank);
        h.inSeed(() -> {
            if (moneyAccounts.list(entityId).stream().noneMatch(m -> m.code().equals(code))) {
                moneyAccounts.upsert(Ids.newId(), new MoneyAccountSetup(entityId, code, MoneyAccountKind.BANK, name,
                        party, name.replace(" current account", " (fictional)"), currency, code, ledgerAccount,
                        opening, from, null, null, null, 0L, null, null, null, null), null, null);
            }
            return null;
        });
    }

    /** NILE.json without its rates and fees, then the provider's own terms (r2c 3.5). */
    private void contract(String party, String kind, String from, Consumer<ObjectNode> terms) {
        ObjectNode t = (ObjectNode) resource("seed/contracts/NILE.json");
        t.putArray("rateCard");
        t.put("extraKgMinor", 0).put("returnFeeMinor", 0).put("vatRateBp", 1400);
        t.putObject("codFee").put("rateBp", 0).put("minMinor", 0).put("maxMinor", 0);
        t.putObject("refusalFee").put("merchantMinor", 0).put("customerMinor", 0);
        t.putObject("tolerance").put("minor", 5).put("bp", 0);
        t.putObject("liability").putObject("DEFAULT").put("rule", "FULL_EXPOSURE");
        terms.accept(t);
        as("finance_manager", LocalDate.parse(from)).put("/api/providers/" + partyId(party) + "/contract",
                o("kind", kind, "effectiveFrom", from, "terms", t, "reason", "Signed agreement (demo)"), "0");
    }

    private JsonNode resource(String path) {
        try (var in = R2cSeedSteps.class.getClassLoader().getResourceAsStream(path)) {
            return json.readTree(in);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private void templates() {
        for (JsonNode t : resource("seed/r2c/templates.json")) {
            R2cWorld.File sample = w.uploads.stream()
                    .filter(f -> f.name().startsWith(t.get("sample").asString())).findFirst().orElseThrow();
            String party = t.path("party").isNull() ? null : t.path("party").asString();
            h.inSeed(() -> {
                install(t.get("name").asString(), StatementKind.valueOf(t.get("kind").asString()), party,
                        t.get("dsl"), sample.name(), sample.bytes());
                return null;
            });
        }
    }

    // --- 9.3 step 2: SA01's go-live ------------------------------------------------------------------------------

    private void goLive() {
        at(SA01);
        String tb = "account_code,account_name,debit,credit\n1110,NNB current account,185000.00,0.00\n"
                + "1300,Inventory,96000.00,0.00\n3100,Share capital,0.00,281000.00\n";
        String banks = "account_code,money_account_code,bank_name,balance_date,balance,currency\n"
                + "1110,NNB-SAR,Najd National Bank (fictional),2026-08-31,185000.00,SAR\n";
        h.upload(SA01, "sa01-opening-tb.csv", "text/csv", tb.getBytes(StandardCharsets.UTF_8),
                StatementKind.OPENING_TB, null);
        h.upload(SA01, "sa01-opening-items-bank-balances.csv", "text/csv", banks.getBytes(StandardCharsets.UTF_8),
                StatementKind.OPENING_ITEMS, null);
        LocalDate on = SeedIds.SA01_CUT_OVER;
        as("accountant", on).post("/api/go-live/tie-outs", null);
        as("accountant", on).post("/api/go-live/submit", o("note", "SA01 opening balances"));
        approve("GO_LIVE", SA01.toString(), "finance_manager", on, true, null);
    }

    // --- 9.3 step 3: the store webhooks --------------------------------------------------------------------------

    private UUID connector(String code) {
        return h.inSeed(connectors::list).stream().filter(c -> c.code().equals(code)).findFirst().orElseThrow().id();
    }

    private static String riyadh(LocalDate day, int hour, int minute) {
        return day + "T" + String.format("%02d:%02d:00+03:00", hour, minute);
    }

    private void salla(UUID connector, String topic, String key, ObjectNode data) {
        ObjectNode body = json.createObjectNode();
        body.put("event", topic);
        body.set("data", data);
        send(connector, topic, "r2c|" + topic + "|" + key, body);
    }

    private void sallaOrders() {
        at(SA01);
        UUID store = connector(SeedIds.SALLA_CONNECTOR);
        for (R2cWorld.SallaOrder order : w.salla) {
            salla(store, "order.created", order.id(), sallaOrder(order, false));
        }
        h.drain();
        for (R2cWorld.SallaOrder order : w.salla) {
            if (order.outcome().equals("CANCELLED")) {
                salla(store, "order.updated", order.id(), sallaOrder(order, true));
                continue;
            }
            if (!order.cod()) {
                salla(store, "order.payment.updated", order.id(), json.createObjectNode().put("order_id", order.id())
                        .put("transaction_id", order.transactionRef()).put("amount", R2cWorld.money(order.total()))
                        .put("method", "card").put("paid_at", riyadh(order.orderedOn(), 11, 5)));
            }
            salla(store, "shipment.created", order.id(), shipment(order, 1, "CREATED", order.orderedOn(), 15));
        }
        h.drain();
        for (R2cWorld.SallaOrder order : w.salla) {
            if (!order.outcome().equals("CANCELLED")) {
                salla(store, "shipment.updated", order.id() + "|2",
                        shipment(order, 2, "IN_TRANSIT", order.orderedOn().plusDays(1), 9));
            }
        }
        h.drain();
        for (R2cWorld.SallaOrder order : w.salla) {
            if (order.outcome().equals("CANCELLED")) {
                continue;
            }
            salla(store, "shipment.updated", order.id() + "|3",
                    shipment(order, 3, order.outcome(), order.finalOn(), 13));
            if (order.outcome().equals("DELIVERED")) {
                String number = "SAL-INV-" + order.number();
                salla(store, "invoice.created", order.id(), json.createObjectNode().put("order_id", order.id())
                        .put("invoice_number", number)
                        .put("uuid", UUID.nameUUIDFromBytes(number.getBytes(StandardCharsets.UTF_8)).toString())
                        .put("issued_at", riyadh(order.finalOn(), 13, 5)));
            }
        }
        h.drain();
        h.settle();
    }

    private ObjectNode sallaOrder(R2cWorld.SallaOrder order, boolean cancelled) {
        ObjectNode data = json.createObjectNode();
        data.put("id", order.id()).put("reference_id", "#SA-" + order.number())
                .put("date", riyadh(order.orderedOn(), 11, order.number() % 60))
                .put("updated_at", cancelled ? riyadh(order.orderedOn(), 18, 0)
                        : riyadh(order.orderedOn(), 11, order.number() % 60))
                .put("currency", "SAR").put("payment_method", order.cod() ? "cod" : "card")
                .put("status", cancelled ? "canceled" : "under_review");
        ArrayNode items = data.putArray("items");
        long tax = 0;
        for (int i = 0; i < order.items().size(); i++) {
            R2cWorld.Item item = order.items().get(i);
            long lineTax = R2cWorld.div(item.price() * item.qty() * 15, 115);
            tax += lineTax;
            items.addObject().put("id", order.id() + "-" + (i + 1)).put("sku", item.sku()).put("name", item.name())
                    .put("quantity", item.qty()).put("price", R2cWorld.money(item.price())).put("tax_rate", "0.15")
                    .put("tax", R2cWorld.money(lineTax));
        }
        data.putObject("amounts").put("sub_total", R2cWorld.money(order.total())).put("shipping", "0.00")
                .put("shipping_tax", "0.00").put("tax", R2cWorld.money(tax))
                .put("total", R2cWorld.money(order.total()));
        data.putObject("customer").put("id", "SC" + order.number()).put("first_name", "Customer")
                .put("last_name", String.valueOf(order.number())).put("mobile", "+96650"
                         + String.format("%07d", order.number()));
        data.putObject("shipping_address").put("region", order.region()).put("city", order.city());
        return data;
    }

    private ObjectNode shipment(R2cWorld.SallaOrder order, int sequence, String status, LocalDate day, int hour) {
        ObjectNode data = json.createObjectNode();
        data.put("order_id", order.id()).put("awb", order.awb()).put("carrier", order.carrier())
                .put("sequence", sequence).put("status", status).put("occurred_at", riyadh(day, hour,
                        order.number() % 60)).put("region", order.region()).put("city", order.city())
                .put("zone", order.zone()).put("weight_grams", 600)
                .put("cod_amount", order.cod() ? R2cWorld.money(order.total()) : "0.00");
        if (status.equals("RETURNED")) {
            data.put("return_reason", "CUSTOMER_REFUSED");
        }
        ArrayNode items = data.putArray("items");
        for (R2cWorld.Item item : order.items()) {
            items.addObject().put("sku", item.sku()).put("quantity", item.qty());
        }
        return data;
    }

    /** EG01's Kemet Pay orders: create, paid, then the parcel's life or the cancellation with its refund. */
    private void cardOrders() {
        at(EG01);
        UUID store = connector(SeedIds.STORE_CONNECTOR);
        UUID courier = connector(SeedIds.COURIER_CONNECTOR);
        for (R2cWorld.CardOrder order : w.cards) {
            send(store, "orders/create", "r2c|order|" + order.number(), cardOrder(order, null));
        }
        h.drain();
        for (R2cWorld.CardOrder order : w.cards) {
            ObjectNode paid = json.createObjectNode().put("id", id(order)).put("gateway", "KEMETPAY")
                    .put("payment_type", "card");
            paid.putArray("transactions").addObject().put("id", order.transactionRef()).put("kind", "capture")
                    .put("amount", R2cWorld.money(order.total()))
                    .put("processed_at", SeedFiles.cairo(order.capturedOn().atTime(12, 5)));
            send(store, "orders/paid", "r2c|paid|" + order.number(), paid);
            if (order.cancelledOn() == null && order.deliveredOn() != null) {
                ObjectNode f = json.createObjectNode();
                f.put("id", id(order) * 10 + 1).put("order_id", id(order)).put("name", "#SB" + order.number() + ".1")
                        .put("status", "success")
                        .put("created_at", SeedFiles.cairo(order.capturedOn().atTime(15, 0)))
                        .put("service", "manual").put("tracking_company", order.provider())
                        .put("tracking_number", awb(order));
                f.putArray("tracking_numbers").add(awb(order));
                f.putNull("shipment_status");
                f.putArray("line_items").addObject().put("id", id(order) * 100 + 1).put("sku", order.sku())
                        .put("quantity", quantity(order));
                send(store, "fulfillments/create", "r2c|fulfil|" + order.number(), f);
            }
        }
        h.drain();
        for (int step = 1; step <= 3; step++) {
            for (R2cWorld.CardOrder order : w.cards) {
                if (order.deliveredOn() != null) {
                    send(courier, "shipments/status", "r2c|status|" + order.number() + "#" + step,
                            courierStatus(order, step));
                }
            }
            h.drain();
        }
        for (R2cWorld.CardOrder order : w.cards) {
            if (order.cancelledOn() == null) {
                continue;
            }
            deliver(store, "orders/cancelled", "r2c|cancel|" + order.number(),
                    cardOrder(order, order.cancelledOn()));
            ObjectNode refund = json.createObjectNode();
            refund.put("id", 9_900_000_000L + order.number()).put("order_id", id(order))
                    .put("created_at", SeedFiles.cairo(order.cancelledOn().atTime(10, 20)))
                    .put("note", "Cancelled before pickup");
            refund.putArray("refund_line_items");
            refund.putArray("transactions").addObject().put("id", "KP-RF-90870001").put("kind", "refund")
                    .put("gateway", "KEMETPAY").put("parent_id", order.transactionRef())
                    .put("amount", R2cWorld.money(order.total()))
                    .put("processed_at", SeedFiles.cairo(order.cancelledOn().atTime(10, 20)));
            deliver(store, "refunds/create", "r2c|refund|" + order.number(), refund);
        }
        h.settle();
    }

    private static long id(R2cWorld.CardOrder order) {
        return 7_800_000_000L + order.number();
    }

    private static String awb(R2cWorld.CardOrder order) {
        return switch (order.provider()) {
            case "SWIFT" -> "SW9";
            case "NILE" -> "NE9";
            default -> "SH9";
        } + String.format("%08d", order.number());
    }

    private static int quantity(R2cWorld.CardOrder order) {
        return 1;
    }

    private ObjectNode cardOrder(R2cWorld.CardOrder order, LocalDate cancelledOn) {
        ObjectNode b = SeedFiles.shopifyOrder(json, id(order), order.number(), order.capturedOn().atTime(12, 0),
                order.sku(), quantity(order), order.total());
        b.put("financial_status", "paid").put("total_outstanding", "0.00").put("tags", "card");
        b.putArray("payment_gateway_names").add("Kemet Pay");
        if (cancelledOn != null) {
            b.put("cancelled_at", SeedFiles.cairo(cancelledOn.atTime(10, 0))).put("cancel_reason", "customer")
                    .put("updated_at", SeedFiles.cairo(cancelledOn.atTime(10, 0)));
        }
        return b;
    }

    private ObjectNode courierStatus(R2cWorld.CardOrder order, int step) {
        LocalDate day = step == 1 ? order.capturedOn() : order.deliveredOn();
        ObjectNode b = json.createObjectNode();
        b.put("awb", awb(order)).put("provider", order.provider()).put("carrier", order.provider())
                .put("kind", "FORWARD").put("sequence", step)
                .put("status", List.of("PICKED_UP", "OUT_FOR_DELIVERY", "DELIVERED").get(step - 1))
                .put("occurredAt", SeedFiles.cairo(day.atTime(step == 1 ? 17 : 8 + 2 * step, order.number() % 60)));
        b.putObject("order").put("id", id(order)).put("name", "#SB" + order.number());
        b.putObject("destination").put("governorate", "Cairo").put("city", "Cairo").put("zone", "CAIRO");
        b.put("declaredWeightGrams", 500).put("currency", "EGP").put("codAmountMinor", 0);
        ObjectNode line = b.putArray("lines").addObject().put("sku", order.sku()).put("quantity", quantity(order));
        if (step == 3) {
            b.put("collectedCodMinor", 0).put("refusalFeeCollectedMinor", 0);
            line.put("deliveredQuantity", quantity(order));
        } else {
            b.putNull("collectedCodMinor").putNull("refusalFeeCollectedMinor");
            line.putNull("deliveredQuantity");
        }
        b.putNull("returnReason");
        b.putArray("returnedLines");
        b.putNull("relatedAwb");
        return b;
    }

    // --- 9.3 step 4: files ---------------------------------------------------------------------------------------

    private static UUID entityOf(R2cWorld.File f) {
        return f.name().startsWith("salla-") || f.name().startsWith("nnb-") || f.name().startsWith("sa01-")
                || f.name().startsWith("ads-tiktok") ? SA01 : EG01;
    }

    private void upload(R2cWorld.File f) {
        StatementKind kind = f.name().startsWith("ads-") ? StatementKind.AD_SPEND
                : f.name().startsWith("sa01-stock") ? StatementKind.STOCK_SNAPSHOT
                : switch (f.party()) {
                    case "SALLA" -> StatementKind.WALLET;
                    case "KEMETPAY" -> StatementKind.PAYOUT;
                    case "SOUQLY" -> StatementKind.MARKETPLACE;
                    default -> StatementKind.BANK;
                };
        h.upload(entityOf(f), f.name(), f.contentType(), f.bytes(), kind,
                f.party() == null ? null : partyId(f.party()));
        if (kind == StatementKind.BANK || kind == StatementKind.WALLET) {
            h.settle(); // the next file's opening balance and matches read the posted ledger
        }
    }

    // --- 9.3 step 5: SA01's bills --------------------------------------------------------------------------------

    private ObjectNode line(int no, String description, String component, String sku, long quantity, long unitMinor,
            String taxCode, String account) {
        ObjectNode l = o("lineNo", no, "description", description, "quantity", quantity, "unitPriceMinor", unitMinor,
                "netMinor", quantity * unitMinor, "taxCode", taxCode, "accountId", ledgerAccount(account).toString());
        if (component != null) {
            l.put("costComponent", component);
        }
        if (sku != null) {
            l.put("sku", sku);
        }
        return l;
    }

    private void bills() {
        at(SA01);
        bill("SAHRA-EG", "SBE-EXP-2026-031", d(11, 22), d(11, 22), "INVENTORY", CONSIGNMENT, true, List.of(
                line(1, "Rose serum", "GOODS", "SB-SRM-001", 240, 3_000, "KSA-OUT-OF-SCOPE", "1300"),
                line(2, "Argan serum", "GOODS", "SB-SRM-002", 180, 2_600, "KSA-OUT-OF-SCOPE", "1300"),
                line(3, "Moisturiser", "GOODS", "SB-MST-002", 120, 2_300, "KSA-OUT-OF-SCOPE", "1300"),
                line(4, "Sun cream", "GOODS", "SB-SUN-001", 60, 2_500, "KSA-OUT-OF-SCOPE", "1300")));
        bill("NAJD-PKG", "NP-88213", d(11, 25), d(11, 26), "PACKAGING", null, true, List.of(
                line(1, "Printed shipping boxes", null, null, 3_000, 300, "KSA-VAT-15-IN", "6410")));
        bill("ZATCA", "CUS-SA-2026-4471", d(11, 29), d(11, 30), "INVENTORY", CONSIGNMENT, false, List.of(
                line(1, "Customs duty", "CUSTOMS", null, 1, 231_000, "KSA-OUT-OF-SCOPE", "1300")));
        bill("JED-CLEAR", "JCC-5521", d(11, 30), d(12, 1), "INVENTORY", CONSIGNMENT, false, List.of(
                line(1, "Customs clearance", "CLEARANCE", null, 1, 120_000, "KSA-VAT-15-IN", "1300")));
    }

    private void bill(String vendor, String number, LocalDate billDate, LocalDate approvedOn, String category,
            String consignment, boolean ownerToo, List<ObjectNode> lines) {
        UUID id = Ids.newId();
        if (h.inSeed(() -> jdbc.sql("""
                        select count(*) from payables.v_bill
                        where entity_id = :e and vendor_invoice_number = :n and state = 'APPROVED'
                        """).param("e", SA01).param("n", number).query(Long.class).single()) > 0) {
            return; // a development run on a checkpoint that already has the bill
        }
        ObjectNode body = o("kind", "INVOICE", "partyId", partyId(vendor).toString(), "vendorInvoiceNumber", number,
                "billDate", billDate.toString(), "receivedOn", billDate.toString(), "currency", "SAR",
                "category", category, "description", number, "acknowledgeDuplicates", false);
        if (consignment != null) {
            body.put("consignmentRef", consignment);
        }
        ArrayNode array = body.putArray("lines");
        lines.forEach(array::add);
        JsonNode bill = as("accountant", billDate).header("If-None-Match", "*")
                .multipartPut("/api/bills/" + id, body, "command", List.of(), null);
        as("accountant", billDate).post("/api/bills/" + id + "/transitions", o("to", "SUBMITTED"),
                bill.has("_etag") ? bill.get("_etag").asString() : bill.path("version").asString());
        approve("BILL", id.toString(), "finance_manager", approvedOn, false, null);
        if (ownerToo) {
            approve("BILL", id.toString(), "owner", approvedOn, false, null);
        }
        String state = as("accountant", approvedOn).get("/api/bills/" + id).path("state").asString();
        if (!"APPROVED".equals(state)) {
            throw new IllegalStateException("SA01 bill " + number + " is " + state + ", expected APPROVED");
        }
    }

    // --- 9.3 steps 6 and 7 ---------------------------------------------------------------------------------------

    private void marginsAndForecasts() {
        h.inSeed(() -> {
            jobs.enqueue(ProfitabilityJobs.REBUILD, new RebuildMargins(SA01, SeedIds.SA01_CUT_OVER, R2cWorld.TODAY));
            jobs.enqueue(ProfitabilityJobs.REBUILD, new RebuildMargins(EG01, SeedIds.CUT_OVER, R2cWorld.TODAY));
            return null;
        });
        h.drain();
        backtests(SA01, d(10, 4));
        backtests(EG01, d(11, 8));
        for (UUID e : List.of(SA01, EG01)) {
            h.inSeed(() -> forecasts.queueSnapshot(e, R2cWorld.TODAY));
            h.drain();
            h.inSeed(() -> jobs.enqueue(TreasuryJobs.EVALUATE_ACCURACY, new EvaluateAccuracy(e)));
            h.drain();
        }
        h.settle();
    }

    private void backtests(UUID entityId, LocalDate from) {
        for (LocalDate sunday = from; !sunday.isAfter(d(11, 29)); sunday = sunday.plusDays(7)) {
            LocalDate asOf = sunday;
            h.inSeed(() -> forecasts.queueBacktest(entityId, asOf));
        }
        h.drain();
    }

    // --- tour samples and labels ---------------------------------------------------------------------------------

    /** The base64 TLV text of a ZATCA QR code (tags 1-5). */
    private static String qr(String seller, String vatNumber, String at, String total, String vat) {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        int tag = 1;
        for (String v : List.of(seller, vatNumber, at, total, vat)) {
            byte[] bytes = v.getBytes(StandardCharsets.UTF_8);
            out.write(tag++);
            out.write(bytes.length);
            out.writeBytes(bytes);
        }
        return Base64.getEncoder().encodeToString(out.toByteArray());
    }

    private void samples() {
        for (R2cWorld.File f : w.samples) {
            h.storeSample(entityOf(f), f.name(), f.contentType(), f.bytes(), f.description(), f.step());
        }
        String ubl;
        try (var in = R2cSeedSteps.class.getClassLoader().getResourceAsStream("seed/r2c/rsf-inv-2026-1187.xml")) {
            ubl = new String(in.readAllBytes(), StandardCharsets.UTF_8).replace("@QR@", qr(
                    "Red Sea Freight Lines (fictional)", "300123456700003", "2026-11-29T10:15:00Z", "6267.50",
                    "817.50"));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        text("rsf-inv-2026-1187.xml", "application/xml", ubl, "Red Sea Freight's UBL invoice of the consignment");
        text("jcc-5521-qr.txt", "text/plain", qr("Jeddah Clearance Co. (fictional)", "300987654300003",
                "2026-11-30T09:40:00Z", "1380.00", "180.00"), "QR code text of the clearance bill JCC-5521");
        text("np-88213-qr.txt", "text/plain", qr("Najd Packaging (fictional)", "310555666700003",
                "2026-11-25T08:20:00Z", "10530.00", "1530.00"),
                "QR code text of NP-88213: its total and VAT differ from the booked bill");
        ObjectNode labels = json.createObjectNode();
        labels.putObject("orderA").put("number", "#SA-10482").put("awb", "FX600104821")
                .put("payoutRef", "SAL-PO-20261129");
        labels.putObject("orderB").put("number", "#SA-10517").put("awb", "NJ700105171")
                .put("payoutRef", "SAL-PO-20261202");
        labels.put("chargebackKey", "CHARGEBACK:KEMETPAY:CB-2026-0457").put("chargebackExposureMinor", 107_000);
        labels.put("feeMismatchKey", "GWFEE:KEMETPAY:KP-TX-91040001").put("feeMismatchExposureMinor", 1_778);
        labels.put("souqlyPayableKey", "PROVIDER_AP:SOUQLY:SQ-20261115").put("souqlyPayableMinor", 231_840);
        labels.put("unallocatedAdSpendKey", "UNALLOCATED:SALLA:" + R2cWorld.UNALLOCATED_DAY)
                .put("unallocatedAdSpendMinor", -41_000);
        labels.set("landedBefore", json.valueToTree(Map.of("SB-SRM-001", 3701, "SB-SRM-002", 3203, "SB-MST-002",
                2845, "SB-SUN-001", 3075)));
        h.storeSample("labels-r2c.json", "application/json", json.writerWithDefaultPrettyPrinter()
                .writeValueAsBytes(labels), "R2c ground truth (r2c 9.6)", "-");
    }

    private void text(String name, String type, String content, String description) {
        h.storeSample(SA01, name, type, content.getBytes(StandardCharsets.UTF_8), description, "2");
    }
}
