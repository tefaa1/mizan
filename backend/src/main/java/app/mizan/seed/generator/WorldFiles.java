package app.mizan.seed.generator;

import app.mizan.seed.generator.GeneratedWorld.BankStatement;
import app.mizan.seed.generator.GeneratedWorld.Customer;
import app.mizan.seed.generator.GeneratedWorld.Order;
import app.mizan.seed.generator.GeneratedWorld.PlantedCase;
import app.mizan.seed.generator.GeneratedWorld.ProviderStatement;
import app.mizan.seed.generator.GeneratedWorld.Shipment;
import app.mizan.seed.generator.GeneratedWorld.WebhookEvent;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import tools.jackson.core.util.DefaultIndenter;
import tools.jackson.core.util.DefaultPrettyPrinter;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectWriter;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** Renders a {@link GeneratedWorld} to its files (docs/spec/generator.md section 2), byte-identical per config. */
public final class WorldFiles {

    static final String XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
    public static final String LABELS = "labels.json";
    public static final String MANIFEST = "manifest.json";
    public static final String WEBHOOKS = "webhooks.jsonl";
    public static final String BACKFILL = "backfill-orders.jsonl";
    public static final String CLAIM_RESPONSE = "swift-claim-response.csv";
    public static final String OPENING_TB = "opening-tb.csv";
    public static final String OPENING_PENDING_COD = "opening-items-swift-pending-cod.csv";
    public static final String OPENING_REMITTANCE = "opening-items-swift-remittance-in-transit.csv";
    public static final String OPENING_BANKS = "opening-items-bank-balances.csv";

    public static final List<String[]> ACCOUNTS = List.of(
            new String[] {"1110", "PCB current account"}, new String[] {"1120", "DTB current account"},
            new String[] {"1150", "Transfers in transit"}, new String[] {"1200", "Cash at courier"},
            new String[] {"1210", "Remittance in transit"}, new String[] {"1300", "Inventory"},
            new String[] {"1410", "Input VAT pending evidence"}, new String[] {"2100", "Provider payable"},
            new String[] {"2200", "Output VAT"}, new String[] {"2300", "Customer deposits"},
            new String[] {"3900", "Opening balance clearing"});

    static final JsonMapper JSON = JsonMapper.builder().build();
    static final ObjectWriter PRETTY = JSON.writer().with(new DefaultPrettyPrinter()
            .withObjectIndenter(new DefaultIndenter("  ", "\n"))
            .withArrayIndenter(new DefaultIndenter("  ", "\n")));
    static final ObjectWriter COMPACT = JSON.writer();

    private WorldFiles() {
    }

    /** Every file of the world, in a stable order (relative path -> bytes); manifest.json last. */
    public static Map<String, byte[]> render(GeneratedWorld w) {
        Map<String, byte[]> files = new LinkedHashMap<>();
        Map<String, String> roles = new LinkedHashMap<>();
        for (ProviderStatement s : w.statements()) {
            files.put(s.fileName(), StatementWriters.render(s));
            roles.put(s.fileName(), s.role());
        }
        for (BankStatement b : w.bankStatements()) {
            files.put(b.fileName(), StatementWriters.render(b));
            roles.put(b.fileName(), b.role());
        }
        files.put(CLAIM_RESPONSE, StatementWriters.claimResponseCsv(w.claimResponse()));
        roles.put(CLAIM_RESPONSE, "TOUR_SAMPLE");
        files.put(OPENING_TB, StatementWriters.openingTb(w.goLive()));
        files.put(OPENING_PENDING_COD, StatementWriters.openingPendingCod(w.goLive()));
        files.put(OPENING_REMITTANCE, StatementWriters.openingRemittancesInTransit(w.goLive()));
        files.put(OPENING_BANKS, StatementWriters.openingBankBalances(w.goLive()));
        for (String f : List.of(OPENING_TB, OPENING_PENDING_COD, OPENING_REMITTANCE, OPENING_BANKS)) {
            roles.put(f, "SEED_UPLOAD");
        }
        files.put(WEBHOOKS, webhooks(w));
        roles.put(WEBHOOKS, "DATA");
        files.put(BACKFILL, backfill(w));
        roles.put(BACKFILL, "DATA");
        files.put(LABELS, pretty(labels(w)));
        roles.put(LABELS, "DATA");
        files.put(MANIFEST, pretty(manifest(w, files, roles)));
        return files;
    }

    public static void writeTo(GeneratedWorld w, Path dir) {
        write(render(w), dir);
    }

    public static void write(Map<String, byte[]> files, Path dir) {
        try {
            for (Map.Entry<String, byte[]> f : files.entrySet()) {
                Path target = dir.resolve(f.getKey());
                Files.createDirectories(target.getParent());
                Files.write(target, f.getValue());
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static byte[] pretty(JsonNode node) {
        return (PRETTY.writeValueAsString(node) + "\n").getBytes(StandardCharsets.UTF_8);
    }

    static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    // ---------------------------------------------------------------- jsonl

    static byte[] webhooks(GeneratedWorld w) {
        StringBuilder sb = new StringBuilder();
        for (WebhookEvent e : w.webhooks()) {
            ObjectNode n = JSON.createObjectNode();
            n.put("seq", e.seq());
            n.put("connector", e.connector());
            n.put("providerEventId", e.providerEventId());
            n.put("topic", e.topic());
            n.put("occurredAt", e.occurredAt().toString());
            n.set("body", e.body());
            sb.append(COMPACT.writeValueAsString(n)).append('\n');
        }
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    static byte[] backfill(GeneratedWorld w) {
        Map<Long, Customer> customers = new LinkedHashMap<>();
        for (Customer c : w.customers()) {
            customers.put(c.id(), c);
        }
        Map<Long, Shipment> forward = new LinkedHashMap<>();
        for (Shipment s : w.shipments()) {
            if (s.kind().equals("FORWARD")) {
                forward.put(s.orderId(), s);
            }
        }
        StringBuilder sb = new StringBuilder();
        for (Order o : w.orders()) {
            if (!o.backfilled()) {
                continue;
            }
            ObjectNode n = JSON.createObjectNode();
            n.set("order", WebhookBuilder.orderBody(o, customers.get(o.customerId()), true, false));
            n.set("shipment", WebhookBuilder.backfillShipment(o, forward.get(o.id())));
            sb.append(COMPACT.writeValueAsString(n)).append('\n');
        }
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    // ---------------------------------------------------------------- labels

    static ObjectNode labels(GeneratedWorld w) {
        GeneratorConfig cfg = w.config();
        ObjectNode root = JSON.createObjectNode();
        ObjectNode gen = root.putObject("generator");
        gen.put("name", "mizan-seed-generator");
        gen.put("formatVersion", 1);
        gen.put("seed", cfg.seed());
        gen.put("heldOut", cfg.heldOut());
        gen.put("effectiveSeed", cfg.effectiveSeed());
        ObjectNode entity = root.putObject("entity");
        entity.put("code", GeneratorConfig.ENTITY_CODE);
        entity.put("name", "Sahra Botanicals Egypt (fictional)");
        entity.put("currency", GeneratorConfig.CURRENCY);
        entity.put("timezone", "Africa/Cairo");
        entity.put("calendar", "EG");
        ObjectNode dates = root.putObject("dates");
        dates.put("historyStart", GeneratorConfig.HISTORY_START.toString());
        dates.put("cutOver", GeneratorConfig.CUT_OVER.toString());
        dates.put("monthEnd", GeneratorConfig.MONTH_END.toString());
        dates.put("businessDate", GeneratorConfig.BUSINESS_DATE.toString());
        dates.put("businessDateAfterAdvance",
                EgCalendar.INSTANCE.addBusinessDays(GeneratorConfig.BUSINESS_DATE, PlantedCases.ADVANCE_BD).toString());
        ArrayNode accounts = root.putArray("accounts");
        for (String[] a : ACCOUNTS) {
            accounts.addObject().put("code", a[0]).put("name", a[1]);
        }
        root.set("counts", counts(w));
        ArrayNode statements = root.putArray("statements");
        for (ProviderStatement s : w.statements()) {
            ObjectNode n = statements.addObject();
            n.put("providerCode", s.providerCode());
            n.put("statementRef", s.statementRef());
            n.put("revision", s.revision());
            n.put("statementKey", s.statementKey());
            n.put("layout", s.layout());
            n.put("fileName", s.fileName());
            n.put("role", s.role());
            n.put("periodStart", s.periodStart().toString());
            n.put("periodEnd", s.periodEnd().toString());
            n.put("statementDate", s.statementDate().toString());
            n.put("lineCount", s.lines().size());
            n.put("codMinor", s.codMinor());
            n.put("feesMinor", s.feesNetMinor());
            n.put("vatMinor", s.vatMinor());
            n.put("netMinor", s.netMinor());
        }
        ArrayNode banks = root.putArray("bankStatements");
        for (BankStatement b : w.bankStatements()) {
            ObjectNode n = banks.addObject();
            n.put("moneyAccountCode", b.moneyAccountCode());
            n.put("ledgerAccountCode", b.ledgerAccountCode());
            n.put("statementRef", b.statementRef());
            n.put("format", b.format());
            n.put("fileName", b.fileName());
            n.put("role", b.role());
            n.put("openingMinor", b.openingMinor());
            n.put("creditsMinor", b.creditsMinor());
            n.put("debitsMinor", b.debitsMinor());
            n.put("closingMinor", b.closingMinor());
            n.put("lineCount", b.lines().size());
        }
        ArrayNode cases = root.putArray("plantedCases");
        for (PlantedCase p : w.planted()) {
            ObjectNode n = cases.addObject();
            n.put("id", p.id());
            n.put("category", p.category());
            n.put("exceptionType", p.exceptionType());
            n.put("providerCode", p.providerCode());
            n.put("awb", p.awb());
            n.put("statementRef", p.statementRef());
            n.put("fileName", p.fileName());
            n.set("facts", toJson(p.facts()));
        }
        return root;
    }

    private static ObjectNode counts(GeneratedWorld w) {
        ObjectNode c = JSON.createObjectNode();
        c.put("products", w.products().size());
        c.put("customers", w.customers().size());
        c.put("orders", w.orders().size());
        c.put("referenceOrders", w.orders().stream().filter(Order::referenceOnly).count());
        c.put("backfilledOrders", w.orders().stream().filter(Order::backfilled).count());
        c.put("novemberOrders", w.orders().stream().filter(o -> !o.referenceOnly()).count());
        c.put("novemberCancelled", w.orders().stream().filter(o -> !o.referenceOnly() && o.cancelledAt() != null)
                .count());
        c.put("novemberUnfulfilled", w.orders().stream()
                .filter(o -> !o.referenceOnly() && o.cancelledAt() == null && o.providerCode() == null).count());
        c.put("novemberEdited", w.orders().stream().filter(o -> o.editedAt() != null).count());
        c.put("shipments", w.shipments().size());
        ObjectNode byProvider = c.putObject("novemberShipmentsByProvider");
        Map<String, Long> counts = new TreeMap<>();
        for (Shipment s : w.shipments()) {
            if (!s.referenceOnly()) {
                counts.merge(s.providerCode(), 1L, Long::sum);
            }
        }
        counts.forEach(byProvider::put);
        ObjectNode byKind = c.putObject("novemberShipmentsByKindAndStatus");
        Map<String, Long> kinds = new TreeMap<>();
        for (Shipment s : w.shipments()) {
            if (!s.referenceOnly()) {
                String key = s.kind() + "/" + s.status() + (s.returnReason() == null ? "" : "/" + s.returnReason());
                kinds.merge(key, 1L, Long::sum);
            }
        }
        kinds.forEach(byKind::put);
        c.put("codChanges", w.shipments().stream().mapToLong(s -> s.codChanges().size()).sum());
        c.put("pendingCodItems", w.goLive().pendingCod().size());
        c.put("webhookEvents", w.webhooks().size());
        ObjectNode byTopic = c.putObject("webhookEventsByTopic");
        Map<String, Long> topics = new TreeMap<>();
        for (WebhookEvent e : w.webhooks()) {
            topics.merge(e.topic(), 1L, Long::sum);
        }
        topics.forEach(byTopic::put);
        return c;
    }

    @SuppressWarnings("unchecked")
    static JsonNode toJson(Object value) {
        if (value == null) {
            return JSON.nullNode();
        }
        if (value instanceof Map<?, ?> m) {
            ObjectNode n = JSON.createObjectNode();
            for (Map.Entry<?, ?> e : m.entrySet()) {
                n.set((String) e.getKey(), toJson(e.getValue()));
            }
            return n;
        }
        if (value instanceof List<?> l) {
            ArrayNode a = JSON.createArrayNode();
            for (Object o : l) {
                a.add(toJson(o));
            }
            return a;
        }
        if (value instanceof Long v) {
            return JSON.getNodeFactory().numberNode(v);
        }
        if (value instanceof Integer v) {
            return JSON.getNodeFactory().numberNode(v);
        }
        if (value instanceof Boolean v) {
            return JSON.getNodeFactory().booleanNode(v);
        }
        if (value instanceof LocalDate d) {
            return JSON.getNodeFactory().stringNode(d.toString());
        }
        return JSON.getNodeFactory().stringNode(value.toString());
    }

    // ---------------------------------------------------------------- manifest

    static ObjectNode manifest(GeneratedWorld w, Map<String, byte[]> files, Map<String, String> roles) {
        ObjectNode root = JSON.createObjectNode();
        root.put("generator", "mizan-seed-generator");
        root.put("seed", w.config().seed());
        root.put("heldOut", w.config().heldOut());
        root.put("businessDate", GeneratorConfig.BUSINESS_DATE.toString());
        ArrayNode list = root.putArray("files");
        Map<String, ProviderStatement> statements = new LinkedHashMap<>();
        for (ProviderStatement s : w.statements()) {
            statements.put(s.fileName(), s);
        }
        Map<String, BankStatement> banks = new LinkedHashMap<>();
        for (BankStatement b : w.bankStatements()) {
            banks.put(b.fileName(), b);
        }
        for (Map.Entry<String, byte[]> f : files.entrySet()) {
            ObjectNode n = list.addObject();
            n.put("name", f.getKey());
            n.put("role", roles.get(f.getKey()));
            n.put("kind", kind(f.getKey(), statements, banks));
            ProviderStatement s = statements.get(f.getKey());
            if (s != null) {
                n.put("providerCode", s.providerCode());
                n.put("statementRef", s.statementRef());
                n.put("revision", s.revision());
                n.put("layout", s.layout());
            }
            BankStatement b = banks.get(f.getKey());
            if (b != null) {
                n.put("moneyAccountCode", b.moneyAccountCode());
                n.put("layout", b.format());
            }
            n.put("bytes", f.getValue().length);
            n.put("sha256", sha256(f.getValue()));
        }
        return root;
    }

    private static String kind(String name, Map<String, ProviderStatement> statements,
                               Map<String, BankStatement> banks) {
        if (statements.containsKey(name)) {
            return "REMITTANCE";
        }
        if (banks.containsKey(name)) {
            return "BANK";
        }
        return switch (name) {
            case CLAIM_RESPONSE -> "COURIER_RESPONSE";
            case OPENING_TB -> "OPENING_TB";
            case OPENING_PENDING_COD, OPENING_REMITTANCE, OPENING_BANKS -> "OPENING_ITEMS";
            default -> "DATA";
        };
    }
}
