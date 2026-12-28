package app.mizan.profitability.internal;

import app.mizan.platform.money.Allocation;
import app.mizan.profitability.internal.MarginModel.Charge;
import app.mizan.profitability.internal.MarginModel.Event;
import app.mizan.profitability.internal.MarginModel.Fee;
import app.mizan.profitability.internal.MarginModel.Line;
import app.mizan.profitability.internal.MarginModel.OrderInput;
import app.mizan.profitability.internal.MarginModel.Payment;
import app.mizan.profitability.internal.MarginModel.Row;
import app.mizan.profitability.internal.MarginModel.Shipment;
import app.mizan.profitability.internal.MarginModel.Source;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/**
 * Order margin rows from their sources (docs/spec/r2c.md 5.1 steps 4-6). Pure: the same inputs always give the same
 * rows, which is what makes an incremental update equal a rebuild.
 *
 * <p>Sign: {@code amountMinor} adds to the margin (income positive, costs negative). Fees are net of VAT.
 * Order-level amounts are split to the lines by largest remainder on line gross (line order = line_no).
 */
final class OrderMarginCalculator {

    static final List<String> COMPONENTS = List.of("REVENUE", "RETURNS", "COGS", "SHIPPING_FEE", "RETURN_FEE",
            "COD_FEE", "PAYMENT_FEE", "PLATFORM_FEE", "MARKETPLACE_FEE", "CHARGEBACK", "AD_SPEND", "OTHER");
    static final Set<String> ORDER_CHANNELS = Set.of("SHOPIFY", "SALLA", "SOUQLY");

    private OrderMarginCalculator() {
    }

    /** The component of a fee by its fee type, else by the provider kind of the statement. */
    static String feeComponent(String feeType, String providerKind) {
        if (feeType != null) {
            switch (feeType) {
                case "DELIVERY", "SHIPPING", "SHIPPING_LABEL", "LABEL", "WEIGHT", "WEIGHT_SURCHARGE":
                    return "SHIPPING_FEE";
                case "RETURN", "RETURN_LABEL", "REFUSAL", "RTO":
                    return "RETURN_FEE";
                case "COD", "COD_FEE":
                    return "COD_FEE";
                case "PAYMENT_FEE", "CAPTURE", "CAPTURE_FEE", "REFUND_FEE", "GATEWAY", "MDR":
                    return "PAYMENT_FEE";
                case "SUBSCRIPTION":
                    return "PLATFORM_FEE";
                case "REFERRAL", "FULFILMENT", "FULFILLMENT", "STORAGE":
                    return "MARKETPLACE_FEE";
                default:
                    break;
            }
        }
        if (providerKind == null) {
            return "OTHER";
        }
        return switch (providerKind) {
            case "GATEWAY" -> "PAYMENT_FEE";
            case "MARKETPLACE" -> "MARKETPLACE_FEE";
            case "PLATFORM_WALLET" -> "PLATFORM_FEE";
            case "COURIER", "AGGREGATOR", "OWN_RIDERS" -> "SHIPPING_FEE";
            default -> "OTHER";
        };
    }

    /** {@code payment_method} dimension: the instrument, else COD; a prepaid order without instrument counts as CARD. */
    static String paymentMethod(String method, String instrument) {
        if ("COD".equals(method)) {
            return "COD";
        }
        if (instrument != null && Set.of("CARD", "WALLET", "BNPL").contains(instrument)) {
            return instrument;
        }
        return "CARD";
    }

    static String paymentClass(String method) {
        return "COD".equals(method) ? "COD" : "PREPAID";
    }

    static String channel(String channel) {
        return ORDER_CHANNELS.contains(channel) ? channel : "SHOPIFY";
    }

    /** Outcome and its date from the shipments (5.1 step 5). */
    record Outcome(String value, LocalDate date) {
    }

    static Outcome outcome(OrderInput o) {
        for (Shipment s : o.shipments()) {
            if ("EXCHANGE".equals(s.kind()) && "DELIVERED".equals(s.status())) {
                return new Outcome("EXCHANGE", s.deliveredOn());
            }
        }
        List<Shipment> forward = forward(o);
        for (String status : List.of("DELIVERED", "PARTIALLY_DELIVERED", "RETURNED", "LOST")) {
            for (Shipment s : forward) {
                if (status.equals(s.status())) {
                    return switch (status) {
                        case "DELIVERED" -> new Outcome("DELIVERED", s.deliveredOn());
                        case "PARTIALLY_DELIVERED" -> new Outcome("PARTIAL", s.deliveredOn());
                        case "RETURNED" -> new Outcome("RTO", s.returnedOn());
                        default -> new Outcome("LOST", s.lostOn());
                    };
                }
            }
        }
        if (forward.isEmpty() && "CANCELLED".equals(o.status())) {
            return new Outcome("CANCELLED", null);
        }
        return new Outcome("PENDING", null);
    }

    static List<Shipment> forward(OrderInput o) {
        return o.shipments().stream()
                .filter(s -> "FORWARD".equals(s.kind()) && !"CANCELLED".equals(s.status()))
                .toList();
    }

    /** Estimated fee outcome of a shipment for {@code settlement.fn_estimate_fees}, or null when none applies. */
    static String estimateOutcome(Shipment s) {
        if (!"FORWARD".equals(s.kind()) || s.pickedUpOn() == null || "CANCELLED".equals(s.status())) {
            return null;
        }
        return "RETURNED".equals(s.status()) ? "RTO" : "DELIVERED";
    }

    // --- commerce orders ------------------------------------------------------------------------------------------

    static List<Row> compute(OrderInput o) {
        if (o.referenceOnly() || o.lines().isEmpty()) {
            return List.of();
        }
        List<Line> lines = o.lines().stream().sorted(Comparator.comparingInt(Line::lineNo)).toList();
        Acc acc = new Acc(lines);
        Outcome outcome = outcome(o);
        String paymentClass = paymentClass(o.paymentMethod());

        boolean actualRevenue = false;
        for (Event e : o.events()) {
            JsonNode p = e.payload();
            Source src = new Source("EVENT", e.eventKey(), 0);
            switch (e.eventType()) {
                case "OrderDelivered", "PartialDelivery" -> {
                    actualRevenue = true;
                    deliveredLines(acc, p.path("lines"), e.eventKey());
                    acc.orderLevel("REVENUE", p.path("shippingNetMinor").asLong(0), false, src);
                }
                case "ExchangeDelivered" -> {
                    actualRevenue = true;
                    deliveredLines(acc, p.path("newLines"), e.eventKey());
                    returnedLines(acc, p.path("returnedLines"), e.eventKey());
                }
                case "ReturnPickupRefundPaidByCourier" -> returnedLines(acc, p.path("lines"), e.eventKey());
                case "RefusalFeeCollected" -> {
                    actualRevenue = true;
                    acc.orderLevel("REVENUE", p.path("feeNetMinor").asLong(0), false, src);
                }
                default -> {
                }
            }
        }
        if (!actualRevenue && "PENDING".equals(outcome.value())) {
            for (Line l : lines) {
                acc.line(l.id(), "REVENUE", l.netMinor(), true, new Source("ORDER", o.orderNumber(), 0));
            }
            acc.orderLevel("REVENUE", o.shippingNetMinor(), true, new Source("ORDER", o.orderNumber(), 0));
        }
        if (!actualRevenue && ("PENDING".equals(outcome.value()) || "LOST".equals(outcome.value()))) {
            for (Line l : lines) {
                if (l.unitCostMinor() != null) {
                    acc.line(l.id(), "COGS", -Math.multiplyExact((long) l.qty(), l.unitCostMinor()), true,
                            new Source("UNIT_COST", l.sku() + "@" + o.orderedOn(), 0));
                }
            }
        }

        // posted charges (settlement.v_order_charge)
        Set<String> chargedAwbs = new HashSet<>();
        Set<String> chargedRefs = new HashSet<>();
        for (Charge c : o.charges()) {
            Source src = new Source("STATEMENT_LINE", c.statementKey() + "#" + c.statementLineId(), 0);
            String kind = c.lineKind() == null ? "" : c.lineKind();
            switch (kind) {
                case "SALE", "RETURN", "REIMBURSEMENT", "RESERVE_HELD", "RESERVE_RELEASED", "CARRY_FORWARD",
                     "PAYOUT", "COD_CREDIT", "PAYMENT_CREDIT", "ADJUSTMENT" -> {
                }
                case "CHARGEBACK" -> acc.orderLevel("CHARGEBACK", -Math.abs(nz(c.amountMinor())), false, src);
                case "CHARGEBACK_REVERSAL" ->
                        acc.orderLevel("CHARGEBACK", Math.abs(nz(c.amountMinor())), false, src);
                case "CHARGEBACK_FEE" -> acc.orderLevel("CHARGEBACK", -nz(c.netMinor()), false, src);
                default -> {
                    if (c.netMinor() == null) {
                        break;
                    }
                    String component = feeComponent(c.feeType(), c.providerKind());
                    acc.orderLevel(component, -c.netMinor(), false, src);
                    if (c.awb() != null) {
                        chargedAwbs.add(c.awb());
                    }
                    if (c.transactionRef() != null && "PAYMENT_FEE".equals(component)) {
                        chargedRefs.add(c.transactionRef());
                    }
                }
            }
        }
        for (Shipment s : o.shipments()) {
            if (estimateOutcome(s) == null || chargedAwbs.contains(s.awb())) {
                continue;
            }
            for (Fee f : s.estimates()) {
                acc.orderLevel(feeComponent(f.feeType(), "COURIER"), -f.netMinor(), true,
                        new Source("ESTIMATE", s.awb() + ":" + f.feeType(), 0));
            }
        }
        if ("PREPAID".equals(paymentClass)) {
            for (Payment pay : o.payments()) {
                if (!"CAPTURE".equals(pay.kind()) || chargedRefs.contains(pay.transactionRef())) {
                    continue;
                }
                for (Fee f : pay.estimates()) {
                    acc.orderLevel("PAYMENT_FEE", -f.netMinor(), true,
                            new Source("ESTIMATE", pay.transactionRef() + ":" + f.feeType(), 0));
                }
            }
        }
        if (o.adShare().amountMinor() != 0) {
            acc.orderLevel("AD_SPEND", o.adShare().amountMinor(), false, o.adShare().sources());
        }

        Shipment first = forward(o).stream().findFirst()
                .orElse(o.shipments().stream().findFirst().orElse(null));
        String key = "ORDER:" + o.orderId();
        List<Row> rows = new ArrayList<>();
        for (Line l : lines) {
            for (String component : COMPONENTS) {
                Cell cell = acc.cells.get(l.id() + "|" + component);
                if (cell == null) {
                    continue;
                }
                String provenance = "AD_SPEND".equals(component) ? "ALLOCATED" : cell.estimated ? "ESTIMATED" : "ACTUAL";
                rows.add(new Row(key, o.orderId(), o.orderNumber(), l.id().toString(), l.sku(), component,
                        provenance, cell.amount, o.currency(), channel(o.channel()),
                        first == null ? null : first.providerPartyId(), first == null ? null : first.carrierPartyId(),
                        paymentMethod(o.paymentMethod(), o.paymentInstrument()), paymentClass, o.region(),
                        outcome.value(), o.orderedOn(), outcome.date(), l.qty(),
                        acc.delivered.getOrDefault(l.id(), 0), List.copyOf(cell.sources)));
            }
        }
        return rows;
    }

    private static void deliveredLines(Acc acc, JsonNode lines, String eventKey) {
        for (JsonNode l : lines) {
            UUID lineId = uuid(l.path("orderLineId"));
            Source src = new Source("EVENT", eventKey, 0);
            acc.lineOrSplit(lineId, "REVENUE", l.path("netMinor").asLong(0), false, src);
            acc.lineOrSplit(lineId, "COGS", -l.path("costMinor").asLong(0), false, src);
            if (lineId != null && acc.byId.containsKey(lineId)) {
                acc.delivered.merge(lineId, l.path("deliveredQty").asInt(0), Integer::sum);
            }
        }
    }

    private static void returnedLines(Acc acc, JsonNode lines, String eventKey) {
        for (JsonNode l : lines) {
            UUID lineId = uuid(l.path("orderLineId"));
            Source src = new Source("EVENT", eventKey, 0);
            acc.lineOrSplit(lineId, "RETURNS", -Math.abs(l.path("netMinor").asLong(0)), false, src);
            acc.lineOrSplit(lineId, "COGS", Math.abs(l.path("costMinor").asLong(0)), false, src);
        }
    }

    // --- marketplace orders (5.1 step 6) --------------------------------------------------------------------------

    /**
     * Rows of {@code MKT:{providerCode}:{orderRef}} from the marketplace's charges only; all ACTUAL. Line key
     * {@code {orderRef}:{sku}} (the charge view carries no line number; decision PRF-1 in docs/spec/r2c.md 15).
     */
    static List<Row> computeMarketplace(String providerCode, UUID providerPartyId, String orderRef, String currency,
            LocalDate orderDate, List<Charge> charges) {
        String key = "MKT:" + providerCode + ":" + orderRef;
        Map<String, long[]> perSku = new LinkedHashMap<>(); // revenue, qty
        for (Charge c : charges) {
            if (c.sku() != null && ("SALE".equals(c.lineKind()) || "RETURN".equals(c.lineKind()))) {
                long[] v = perSku.computeIfAbsent(c.sku(), s -> new long[2]);
                if ("SALE".equals(c.lineKind())) {
                    v[0] += Math.abs(nz(c.netMinor()));
                    v[1] += c.qty() == null ? 0 : Math.abs(c.qty());
                }
            }
        }
        if (perSku.isEmpty()) {
            perSku.put("-", new long[2]);
        }
        List<String> skus = new ArrayList<>(perSku.keySet());
        Map<String, Cell> cells = new HashMap<>();
        long[] weights = skus.stream().mapToLong(s -> Math.max(perSku.get(s)[0], 0)).toArray();
        if (java.util.Arrays.stream(weights).sum() == 0) {
            java.util.Arrays.fill(weights, 1);
        }
        for (Charge c : charges) {
            Source src = new Source("STATEMENT_LINE", c.statementKey() + "#" + c.statementLineId(), 0);
            String kind = c.lineKind() == null ? "" : c.lineKind();
            switch (kind) {
                case "SALE" -> {
                    addCell(cells, c.sku(), "REVENUE", Math.abs(nz(c.netMinor())), src);
                    addCell(cells, c.sku(), "COGS", -Math.abs(nz(c.costMinor())), src);
                }
                case "RETURN" -> {
                    addCell(cells, c.sku(), "RETURNS", -Math.abs(nz(c.netMinor())), src);
                    addCell(cells, c.sku(), "COGS", Math.abs(nz(c.costMinor())), src);
                }
                case "REIMBURSEMENT" -> split(cells, skus, weights, "OTHER", Math.abs(nz(c.amountMinor())), src);
                case "FEE" -> {
                    long fee = -nz(c.netMinor());
                    if (c.sku() != null && perSku.containsKey(c.sku())) {
                        addCell(cells, c.sku(), "MARKETPLACE_FEE", fee, src);
                    } else {
                        split(cells, skus, weights, "MARKETPLACE_FEE", fee, src);
                    }
                }
                default -> {
                }
            }
        }
        List<Row> rows = new ArrayList<>();
        for (String sku : skus) {
            for (String component : COMPONENTS) {
                Cell cell = cells.get(sku + "|" + component);
                if (cell == null) {
                    continue;
                }
                long qty = perSku.get(sku)[1];
                rows.add(new Row(key, null, orderRef, orderRef + ":" + sku, sku, component, "ACTUAL", cell.amount,
                        currency, "SOUQLY", providerPartyId, null, "MARKETPLACE", "PREPAID", null, "DELIVERED",
                        orderDate, orderDate, (int) qty, (int) qty, List.copyOf(cell.sources)));
            }
        }
        return rows;
    }

    private static void addCell(Map<String, Cell> cells, String sku, String component, long amount, Source src) {
        Cell cell = cells.computeIfAbsent(sku + "|" + component, k -> new Cell());
        cell.amount += amount;
        cell.sources.add(new Source(src.type(), src.ref(), amount));
    }

    private static void split(Map<String, Cell> cells, List<String> skus, long[] weights, String component,
            long amount, Source src) {
        long[] shares = Allocation.largestRemainder(amount, weights);
        for (int i = 0; i < skus.size(); i++) {
            addCell(cells, skus.get(i), component, shares[i], src);
        }
    }

    // --- helpers ----------------------------------------------------------------------------------------------------

    static long nz(Long v) {
        return v == null ? 0 : v;
    }

    static UUID uuid(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return null;
        }
        try {
            return UUID.fromString(node.asString());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    static final class Cell {
        long amount;
        boolean estimated;
        final List<Source> sources = new ArrayList<>();
    }

    /** Accumulates amounts per (line, component). */
    static final class Acc {
        final List<Line> lines;
        final Map<UUID, Line> byId = new HashMap<>();
        final Map<String, Cell> cells = new HashMap<>();
        final Map<UUID, Integer> delivered = new HashMap<>();
        final long[] weights;

        Acc(List<Line> lines) {
            this.lines = lines;
            lines.forEach(l -> byId.put(l.id(), l));
            long[] w = lines.stream().mapToLong(l -> Math.max(l.grossMinor(), 0)).toArray();
            if (java.util.Arrays.stream(w).sum() == 0) {
                w = lines.stream().mapToLong(l -> Math.max(l.qty(), 0)).toArray();
            }
            if (java.util.Arrays.stream(w).sum() == 0) {
                java.util.Arrays.fill(w, 1);
            }
            weights = w;
        }

        void line(UUID lineId, String component, long amount, boolean estimated, Source src) {
            Cell cell = cells.computeIfAbsent(lineId + "|" + component, k -> new Cell());
            cell.amount += amount;
            cell.estimated |= estimated;
            cell.sources.add(new Source(src.type(), src.ref(), amount));
        }

        void lineOrSplit(UUID lineId, String component, long amount, boolean estimated, Source src) {
            if (lineId != null && byId.containsKey(lineId)) {
                line(lineId, component, amount, estimated, src);
            } else {
                orderLevel(component, amount, estimated, src);
            }
        }

        void orderLevel(String component, long amount, boolean estimated, Source src) {
            if (amount == 0) {
                return;
            }
            long[] shares = Allocation.largestRemainder(amount, weights);
            for (int i = 0; i < lines.size(); i++) {
                line(lines.get(i).id(), component, shares[i], estimated, src);
            }
        }

        void orderLevel(String component, long amount, boolean estimated, List<Source> sources) {
            if (amount == 0) {
                return;
            }
            long[] shares = Allocation.largestRemainder(amount, weights);
            for (int i = 0; i < lines.size(); i++) {
                Cell cell = cells.computeIfAbsent(lines.get(i).id() + "|" + component, k -> new Cell());
                cell.amount += shares[i];
                cell.estimated |= estimated;
                cell.sources.addAll(sources);
            }
        }
    }
}
