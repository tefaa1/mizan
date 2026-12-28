package app.mizan.commerce.sync;

import app.mizan.commerce.CashCollected;
import app.mizan.commerce.CommerceEvent;
import app.mizan.commerce.DeliveredLine;
import app.mizan.commerce.ExchangeDelivered;
import app.mizan.commerce.OrderDelivered;
import app.mizan.commerce.PartialDelivery;
import app.mizan.commerce.PaymentMethod;
import app.mizan.commerce.RefusalFeeCollected;
import app.mizan.commerce.ReturnPickupRefundPaidByCourier;
import app.mizan.commerce.ShipmentKind;
import app.mizan.commerce.ShipmentStatus;
import app.mizan.commerce.sync.History.QtyLine;
import app.mizan.commerce.sync.History.StatusEntry;
import app.mizan.commerce.sync.ShipmentRow.LineRow;
import app.mizan.platform.money.Allocation;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * The amounts a shipment's final state implies (docs/spec/commerce.md 7.4-7.9): delivered quantities, concession
 * allocation, delivered gross/VAT/net per line, unit costs, {@code cod_due_minor} and the business event. Pure: the
 * caller supplies the order facts, the related forward shipment's frozen lines, unit costs and list prices.
 */
public final class Pricing {

    private Pricing() {
    }

    /** An order line as pricing needs it. */
    public record OrderLineFacts(UUID id, String sku, int qty, long grossMinor, long vatMinor, String taxCode,
            int vatRateBp) {
    }

    /** The order as pricing needs it. */
    public record OrderFacts(UUID id, String orderNumber, PaymentMethod paymentMethod, String currency,
            long shippingGrossMinor, long shippingVatMinor, String shippingTaxCode, Map<UUID, OrderLineFacts> lines,
            long prepaidBalanceMinor, String channel) {

        /** R1 shape: no prepayment, Shopify channel. */
        public OrderFacts(UUID id, String orderNumber, PaymentMethod paymentMethod, String currency,
                long shippingGrossMinor, long shippingVatMinor, String shippingTaxCode,
                Map<UUID, OrderLineFacts> lines) {
            this(id, orderNumber, paymentMethod, currency, shippingGrossMinor, shippingVatMinor, shippingTaxCode,
                    lines, 0, "SHOPIFY");
        }
    }

    /**
     * Everything pricing reads besides the shipment.
     *
     * @param firstForward    no other FORWARD shipment of the order has delivered with frozen amounts (7.6)
     * @param depositsMinor   the expected COD of the order's DELIVERED CASH_COLLECTION shipments (7.6)
     * @param relatedOut      the OUT lines of the related forward shipment (exchange and return pickup originals)
     * @param unitCost        unit cost of a product on a date, {@code null} when the entity has none
     * @param listPrice       list price of a product, {@code null} when unknown (exchange replacement weights)
     * @param standardRateBp  the entity's standard VAT rate (refusal fees, replacements without an order line)
     * @param standardTaxCode its output VAT code
     */
    public record Context(OrderFacts order, boolean firstForward, long depositsMinor, List<LineRow> relatedOut,
            BiFunction<UUID, LocalDate, Long> unitCost, Function<UUID, Long> listPrice, int standardRateBp,
            String standardTaxCode) {
    }

    /** The result: either frozen amounts (and maybe an event) or a blocked posting. */
    public sealed interface Result permits Frozen, Blocked {
    }

    /**
     * Amounts to freeze. {@code event} is null when the state posts nothing (reference-only, returned without a fee).
     * {@code costMissing} lists the SKUs priced at cost 0.
     */
    public record Frozen(long codDueMinor, CommerceEvent event, List<String> costMissing) implements Result {
    }

    /** Posting is blocked by a guard; nothing is frozen. */
    public record Blocked(String reason, String detail) implements Result {
    }

    /** VAT inside a VAT-inclusive gross at {@code rateBp}: {@code HALF_UP(gross * rate / (10000 + rate))} (7.2). */
    public static long vatInGross(long grossMinor, int rateBp) {
        if (rateBp == 0 || grossMinor == 0) {
            return 0;
        }
        return BigDecimal.valueOf(grossMinor).multiply(BigDecimal.valueOf(rateBp))
                .divide(BigDecimal.valueOf(10_000L + rateBp), 0, RoundingMode.HALF_UP).longValueExact();
    }

    /** {@code HALF_UP(amount * part / whole)}. */
    public static long proRata(long amount, long part, long whole) {
        if (whole == 0) {
            throw new IllegalArgumentException("whole must not be 0");
        }
        if (part == whole) {
            return amount;
        }
        return BigDecimal.valueOf(amount).multiply(BigDecimal.valueOf(part))
                .divide(BigDecimal.valueOf(whole), 0, RoundingMode.HALF_UP).longValueExact();
    }

    /**
     * Sets the delivered quantities of the lines from the final event (6.1 final handling step 2): OUT lines match
     * {@code lines[]} by SKU in line order, BACK lines {@code returnedLines[]}; a RETURNED shipment delivers 0 of every
     * OUT line and nothing back.
     */
    static Map<LineRow, Integer> deliveredQuantities(ShipmentRow row, StatusEntry fin) {
        Map<LineRow, Integer> out = new HashMap<>();
        boolean returned = row.status == ShipmentStatus.RETURNED;
        List<QtyLine> pool = new ArrayList<>(fin.lines());
        for (LineRow line : row.out()) {
            if (returned) {
                out.put(line, 0);
                continue;
            }
            QtyLine match = null;
            for (QtyLine q : pool) {
                if (q.sku().equalsIgnoreCase(line.sku)) {
                    match = q;
                    break;
                }
            }
            if (match != null) {
                pool.remove(match);
            }
            int delivered = match == null || match.deliveredQuantity() == null ? line.qty
                    : Math.min(line.qty, match.deliveredQuantity());
            out.put(line, delivered);
        }
        for (LineRow line : row.back()) {
            out.put(line, returned ? null : line.qty);
        }
        return out;
    }

    /** Prices the final state of {@code row} (status final, final entry present) and builds its event. */
    public static Result price(ShipmentRow row, Context ctx) {
        StatusEntry fin = row.finalEntry().orElseThrow(() -> new IllegalStateException("not final: " + row.id));
        LocalDate on = row.finalOn();
        Map<LineRow, Integer> quantities = deliveredQuantities(row, fin);
        List<String> costMissing = new ArrayList<>();
        Long expected = row.expectedCod();
        long fee = row.refusalFeeMinor == null ? 0 : row.refusalFeeMinor;

        if (row.status == ShipmentStatus.RETURNED) {
            for (LineRow line : row.out()) {
                setDelivered(line, 0, 0, 0);
                line.concessionMinor = 0;
                line.unitCostMinor = cost(ctx, line, on, null);
                line.costMinor = 0L;
            }
            for (LineRow line : row.back()) {
                clearDelivered(line);
            }
            CommerceEvent event = null;
            if (fee > 0 && !row.referenceOnly) {
                int rate = ctx.standardRateBp();
                long vat = vatInGross(fee, rate);
                String code = ctx.order().shippingTaxCode() != null ? ctx.order().shippingTaxCode()
                        : ctx.standardTaxCode();
                try {
                    event = new RefusalFeeCollected(row.id, row.awbNormalized, row.providerPartyId, on, fee, fee - vat,
                            vat, row.currency, code, row.orderId);
                } catch (IllegalArgumentException e) {
                    return new Blocked("invalid_payload", e.getMessage());
                }
            }
            return new Frozen(fee, event, costMissing);
        }
        if (expected == null) {
            return new Blocked("cod_unknown", "the shipment has no COD amount");
        }
        return switch (row.kind) {
            case FORWARD -> forward(row, ctx, quantities, expected, on, costMissing);
            case EXCHANGE -> exchange(row, ctx, expected, on, costMissing);
            case RETURN_PICKUP -> returnPickup(row, ctx, expected, on, costMissing);
            case CASH_COLLECTION -> cashCollection(row, expected, on, costMissing);
        };
    }

    private static Result forward(ShipmentRow row, Context ctx, Map<LineRow, Integer> quantities, long expected,
            LocalDate on, List<String> costMissing) {
        List<LineRow> out = row.out();
        if (out.isEmpty()) {
            return new Blocked("no_lines", "the forward shipment has no lines");
        }
        OrderFacts order = ctx.order();
        boolean prepaidOrder = order.paymentMethod() == PaymentMethod.PREPAID;
        if (prepaidOrder && order.prepaidBalanceMinor() <= 0) {
            return new Blocked("prepaid_not_supported", "the prepaid order has no captured payment");
        }
        long shipping = ctx.firstForward() ? order.shippingGrossMinor() : 0;
        long shippingVat = ctx.firstForward() ? order.shippingVatMinor() : 0;
        long deposit = ctx.firstForward() ? ctx.depositsMinor() : 0;
        long linesGross = out.stream().mapToLong(l -> l.grossMinor).sum();
        // r2c 4.5: prepaidMinor = min(captured - refunded, delivered gross); applied on the first forward shipment
        long prepaidCap = prepaidOrder && ctx.firstForward() ? order.prepaidBalanceMinor() : 0;
        long concession = prepaidOrder ? 0 : linesGross + shipping - deposit - expected;
        if (Math.abs(concession) > linesGross) {
            return new Blocked("concession_exceeds_lines", "concession " + concession + " exceeds the lines' gross "
                    + linesGross);
        }
        long[] shares = new long[out.size()];
        if (concession != 0) {
            long[] weights = out.stream().mapToLong(l -> l.grossMinor).toArray();
            shares = Allocation.largestRemainder(concession, weights);
        }
        long deliveredTotal = 0;
        List<DeliveredLine> lines = new ArrayList<>();
        for (int i = 0; i < out.size(); i++) {
            LineRow line = out.get(i);
            int dq = quantities.get(line);
            long adjusted = line.grossMinor - shares[i];
            long gross = dq == line.qty ? adjusted : proRata(adjusted, dq, line.qty);
            int rate = rate(line, ctx);
            long vat;
            OrderLineFacts ol = line.orderLineId == null ? null : order.lines().get(line.orderLineId);
            if (shares[i] == 0 && dq == line.qty && ol != null) {
                vat = proRata(ol.vatMinor(), line.qty, ol.qty());
            } else {
                vat = vatInGross(gross, rate);
            }
            line.concessionMinor = shares[i];
            setDelivered(line, dq, gross, vat);
            Long unit = cost(ctx, line, on, costMissing);
            line.unitCostMinor = unit;
            line.costMinor = unit == null ? 0 : unit * dq;
            deliveredTotal += gross;
            lines.add(new DeliveredLine(line.orderLineId, line.sku, line.qty, dq, gross, gross - vat, vat,
                    taxCode(line, ctx), line.costMinor));
        }
        long prepaid = Math.min(prepaidCap, Math.max(0, deliveredTotal + shipping - deposit));
        long codDue = deliveredTotal + shipping - deposit - prepaid;
        String paymentClass = order.paymentMethod().name();
        if (row.referenceOnly) {
            return new Frozen(codDue, null, costMissing);
        }
        try {
            CommerceEvent event = row.status == ShipmentStatus.DELIVERED
                    ? new OrderDelivered(row.id, row.awbNormalized, order.id(), order.orderNumber(), row.providerPartyId,
                    on, codDue, lines, shipping, shipping - shippingVat, shippingVat, row.currency, deposit,
                    order.shippingTaxCode(), prepaid, paymentClass, order.channel())
                    : new PartialDelivery(row.id, row.awbNormalized, order.id(), order.orderNumber(),
                    row.providerPartyId, on, codDue, lines, shipping, shipping - shippingVat, shippingVat, row.currency,
                    deposit, order.shippingTaxCode(), prepaid, paymentClass, order.channel());
            return new Frozen(codDue, event, costMissing);
        } catch (IllegalArgumentException e) {
            return new Blocked("invalid_payload", e.getMessage());
        }
    }

    /** Prices the BACK lines from the related forward shipment's delivered amounts (7.5), else the order lines. */
    private static List<DeliveredLine> priceBack(ShipmentRow row, Context ctx, LocalDate on, List<String> costMissing) {
        List<DeliveredLine> lines = new ArrayList<>();
        List<LineRow> pool = new ArrayList<>(ctx.relatedOut() == null ? List.of() : ctx.relatedOut());
        for (LineRow line : row.back()) {
            LineRow source = null;
            for (LineRow candidate : pool) {
                boolean sameLine = line.orderLineId != null && line.orderLineId.equals(candidate.orderLineId);
                boolean sameSku = candidate.sku.equalsIgnoreCase(line.sku);
                if ((sameLine || sameSku) && candidate.deliveredQty != null && candidate.deliveredQty > 0) {
                    source = candidate;
                    break;
                }
            }
            long gross;
            long vat;
            Long unit;
            String code;
            int rate;
            if (source != null) {
                gross = proRata(source.deliveredGrossMinor, line.qty, source.deliveredQty);
                vat = proRata(source.deliveredVatMinor, line.qty, source.deliveredQty);
                unit = source.unitCostMinor;
                code = source.taxCode;
                rate = source.vatRateBp == null ? ctx.standardRateBp() : source.vatRateBp;
                if (line.orderLineId == null) {
                    line.orderLineId = source.orderLineId;
                }
            } else {
                OrderLineFacts ol = line.orderLineId == null ? null : ctx.order().lines().get(line.orderLineId);
                if (ol == null) {
                    ol = ctx.order().lines().values().stream().filter(o -> o.sku().equalsIgnoreCase(line.sku))
                            .findFirst().orElse(null);
                }
                if (ol != null) {
                    gross = proRata(ol.grossMinor(), line.qty, ol.qty());
                    vat = proRata(ol.vatMinor(), line.qty, ol.qty());
                    code = ol.taxCode();
                    rate = ol.vatRateBp();
                } else {
                    gross = line.grossMinor;
                    rate = ctx.standardRateBp();
                    vat = vatInGross(gross, rate);
                    code = ctx.standardTaxCode();
                }
                unit = cost(ctx, line, on, costMissing);
            }
            if (source != null && unit == null) {
                unit = cost(ctx, line, on, costMissing);
            }
            line.grossMinor = gross;
            line.concessionMinor = 0;
            line.taxCode = code;
            line.vatRateBp = rate;
            setDelivered(line, line.qty, gross, vat);
            line.unitCostMinor = unit;
            line.costMinor = unit == null ? 0 : unit * line.qty;
            lines.add(new DeliveredLine(line.orderLineId, line.sku, line.qty, line.qty, gross, gross - vat, vat, code,
                    line.costMinor));
            if (source != null) {
                pool.remove(source);
            }
        }
        return lines;
    }

    private static Result exchange(ShipmentRow row, Context ctx, long expected, LocalDate on,
            List<String> costMissing) {
        if (expected < 0) {
            return new Blocked("cheaper_exchange_is_a_refund", "the exchange's COD " + expected + " is negative");
        }
        List<LineRow> out = row.out();
        if (out.isEmpty() || row.back().isEmpty()) {
            return new Blocked("exchange_without_lines", "an exchange needs new and returned lines");
        }
        List<DeliveredLine> returned = priceBack(row, ctx, on, costMissing);
        long newGross = expected + returned.stream().mapToLong(DeliveredLine::grossMinor).sum();
        long[] weights = new long[out.size()];
        for (int i = 0; i < out.size(); i++) {
            LineRow line = out.get(i);
            Long price = line.productId == null ? null : ctx.listPrice().apply(line.productId);
            weights[i] = (price == null || price <= 0 ? 1 : price) * line.qty;
        }
        long[] shares = Allocation.largestRemainder(newGross, weights);
        List<DeliveredLine> fresh = new ArrayList<>();
        for (int i = 0; i < out.size(); i++) {
            LineRow line = out.get(i);
            int rate = rate(line, ctx);
            String code = taxCode(line, ctx);
            long gross = shares[i];
            long vat = vatInGross(gross, rate);
            line.grossMinor = gross;
            line.concessionMinor = 0;
            line.taxCode = code;
            line.vatRateBp = rate;
            setDelivered(line, line.qty, gross, vat);
            Long unit = cost(ctx, line, on, costMissing);
            line.unitCostMinor = unit;
            line.costMinor = unit == null ? 0 : unit * line.qty;
            fresh.add(new DeliveredLine(line.orderLineId, line.sku, line.qty, line.qty, gross, gross - vat, vat, code,
                    line.costMinor));
        }
        if (row.referenceOnly) {
            return new Frozen(expected, null, costMissing);
        }
        try {
            return new Frozen(expected, new ExchangeDelivered(row.id, row.awbNormalized, row.providerPartyId, on,
                    expected, returned, fresh, row.currency, row.orderId, row.relatedShipmentId), costMissing);
        } catch (IllegalArgumentException e) {
            return new Blocked("invalid_payload", e.getMessage());
        }
    }

    private static Result returnPickup(ShipmentRow row, Context ctx, long expected, LocalDate on,
            List<String> costMissing) {
        if (row.back().isEmpty()) {
            return new Blocked("return_pickup_without_lines", "a return pickup needs the collected lines");
        }
        for (LineRow line : row.out()) {
            setDelivered(line, line.qty, 0, 0);
            line.costMinor = 0L;
        }
        List<DeliveredLine> lines = priceBack(row, ctx, on, costMissing);
        long refund = lines.stream().mapToLong(DeliveredLine::grossMinor).sum();
        if (refund != -expected) {
            return new Blocked("refund_differs_from_items", "refund " + (-expected) + " differs from the items' value "
                    + refund);
        }
        if (row.referenceOnly) {
            return new Frozen(expected, null, costMissing);
        }
        try {
            return new Frozen(expected, new ReturnPickupRefundPaidByCourier(row.id, row.awbNormalized,
                    row.providerPartyId, on, refund, lines, row.currency, row.orderId, row.relatedShipmentId),
                    costMissing);
        } catch (IllegalArgumentException e) {
            return new Blocked("invalid_payload", e.getMessage());
        }
    }

    private static Result cashCollection(ShipmentRow row, long expected, LocalDate on, List<String> costMissing) {
        if (expected <= 0) {
            return new Blocked("cash_collection_without_amount", "a cash collection needs a positive COD");
        }
        if (row.referenceOnly) {
            return new Frozen(expected, null, costMissing);
        }
        try {
            return new Frozen(expected, new CashCollected(row.id, row.awbNormalized, row.orderId, on, expected,
                    row.currency, row.providerPartyId), costMissing);
        } catch (IllegalArgumentException e) {
            return new Blocked("invalid_payload", e.getMessage());
        }
    }

    private static int rate(LineRow line, Context ctx) {
        if (line.vatRateBp != null) {
            return line.vatRateBp;
        }
        OrderLineFacts ol = line.orderLineId == null ? null : ctx.order().lines().get(line.orderLineId);
        return ol != null ? ol.vatRateBp() : ctx.standardRateBp();
    }

    private static String taxCode(LineRow line, Context ctx) {
        if (line.taxCode != null) {
            return line.taxCode;
        }
        OrderLineFacts ol = line.orderLineId == null ? null : ctx.order().lines().get(line.orderLineId);
        return ol != null ? ol.taxCode() : ctx.standardTaxCode();
    }

    private static Long cost(Context ctx, LineRow line, LocalDate on, List<String> costMissing) {
        Long unit = line.productId == null ? null : ctx.unitCost().apply(line.productId, on);
        if (unit == null && costMissing != null && !costMissing.contains(line.sku)) {
            costMissing.add(line.sku);
        }
        return unit;
    }

    private static void setDelivered(LineRow line, int qty, long gross, long vat) {
        line.deliveredQty = qty;
        line.deliveredGrossMinor = gross;
        line.deliveredVatMinor = vat;
        line.deliveredNetMinor = gross - vat;
        line.dirty = true;
    }

    private static void clearDelivered(LineRow line) {
        line.deliveredQty = null;
        line.deliveredGrossMinor = null;
        line.deliveredVatMinor = null;
        line.deliveredNetMinor = null;
        line.dirty = true;
    }
}
