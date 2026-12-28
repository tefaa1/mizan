package app.mizan.settlement.internal;

import app.mizan.settlement.internal.Model.CodChange;
import app.mizan.settlement.internal.Model.Shipment;
import app.mizan.settlement.internal.Model.ShipmentLine;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

/**
 * The COD a matched line should carry (settlement.md 6.7): the base COD before out-for-delivery from the COD history,
 * explained by the shipment's kind and status (partial deliveries, refusal fees, returns), and the status classes that
 * make a STATUS_CONFLICT. Pure.
 */
final class CodExpectation {

    /** Shipment statuses commerce reaches at the end of a parcel's journey. */
    static final Set<String> FINAL = Set.of("DELIVERED", "PARTIALLY_DELIVERED", "RETURNED", "LOST");

    private CodExpectation() {
    }

    /**
     * Why a line should carry what it carries.
     *
     * @param baseMinor         COD before out-for-delivery
     * @param reductionMinor    undelivered gross of a partial delivery (0 otherwise)
     * @param expectedMinor     the explained COD
     * @param status            the status the expectation used (the feed's when final)
     */
    record Explanation(long baseMinor, long reductionMinor, long expectedMinor, String status, String returnReason) {
    }

    /**
     * Base COD: the new amount of the last change before out-for-delivery; else, when every change came later, the old
     * amount of the first change; else {@code v_shipment.expected_cod_minor} (0 when unknown).
     */
    static long base(List<CodChange> changes, Long expectedCodMinor) {
        List<CodChange> ordered = changes.stream().sorted(Comparator.comparingInt(CodChange::seq)).toList();
        CodChange lastBefore = null;
        for (CodChange change : ordered) {
            if (change.beforeOutForDelivery()) {
                lastBefore = change;
            }
        }
        if (lastBefore != null) {
            return lastBefore.newMinor();
        }
        if (!ordered.isEmpty()) {
            return ordered.getFirst().oldMinor();
        }
        return expectedCodMinor == null ? 0 : expectedCodMinor;
    }

    /**
     * The gross a partial delivery did not collect: over the OUT lines with a delivered quantity,
     * {@code gross - delivered gross}, the delivered gross being {@code HALF_UP(gross x delivered / qty)} unless
     * commerce recorded it.
     */
    static long undeliveredGross(List<ShipmentLine> lines) {
        long reduction = 0;
        for (ShipmentLine line : lines) {
            if (!"OUT".equals(line.direction()) || line.deliveredQty() == null || line.qty() <= 0) {
                continue;
            }
            // commerce: delivered gross = HALF_UP((gross - concession) x delivered / qty); the concession is already
            // out of the base COD, so only the undelivered part of the adjusted gross reduces it
            long adjusted = line.grossMinor() - line.concessionMinor();
            long delivered = line.deliveredGrossMinor() != null ? line.deliveredGrossMinor()
                    : BigDecimal.valueOf(adjusted).multiply(BigDecimal.valueOf(line.deliveredQty()))
                            .divide(BigDecimal.valueOf(line.qty()), 0, RoundingMode.HALF_UP).longValueExact();
            reduction += adjusted - delivered;
        }
        return reduction;
    }

    /** The commerce status a statement status implies: EXCHANGE, RETURN_PICKUP and CASH_COLLECTION are deliveries. */
    static String impliedStatus(String statementStatus) {
        if (statementStatus == null) {
            return null;
        }
        return switch (statementStatus) {
            case "EXCHANGE", "RETURN_PICKUP", "CASH_COLLECTION" -> "DELIVERED";
            default -> statementStatus;
        };
    }

    private static String statusClass(String status) {
        return switch (status) {
            case "DELIVERED", "PARTIALLY_DELIVERED" -> "DELIVERED";
            case "RETURNED", "LOST" -> "RETURNED";
            default -> status;
        };
    }

    /**
     * STATUS_CONFLICT: the feed's status is final and its class (delivered or returned) differs from the class the
     * statement implies. A non-final feed status never conflicts (the feed may lag).
     */
    static boolean conflicts(String statementStatus, String shipmentStatus) {
        String implied = impliedStatus(statementStatus);
        if (implied == null || shipmentStatus == null || !FINAL.contains(shipmentStatus)
                || !FINAL.contains(implied)) {
            return false;
        }
        return !statusClass(implied).equals(statusClass(shipmentStatus));
    }

    /**
     * The explained COD of a matched shipment. The status is the feed's when final (commerce is the record of status),
     * else the one the statement implies.
     */
    static Explanation explain(Shipment shipment, List<CodChange> changes, List<ShipmentLine> lines,
            String statementStatus, String statementReturnReason) {
        long base = base(changes, shipment.expectedCodMinor());
        String status = FINAL.contains(shipment.status()) ? shipment.status() : impliedStatus(statementStatus);
        String returnReason = shipment.returnReason() != null ? shipment.returnReason() : statementReturnReason;
        String kind = shipment.kind() == null ? "FORWARD" : shipment.kind();
        if (!"FORWARD".equals(kind)) {
            return new Explanation(base, 0, base, status, returnReason);
        }
        if (status == null) {
            status = "DELIVERED";
        }
        return switch (status) {
            case "PARTIALLY_DELIVERED" -> {
                long reduction = undeliveredGross(lines);
                yield new Explanation(base, reduction, base - reduction, status, returnReason);
            }
            case "RETURNED" -> {
                // commerce keeps the customer's refusal fee in refusal_fee_minor (the feed's
                // refusalFeeCollectedMinor); final_cod_minor is the collected COD of the final event
                long refusal = "REFUSED".equals(returnReason)
                        ? Math.max(firstNonNull(shipment.refusalFeeMinor(), 0L), firstNonNull(shipment.finalCodMinor(),
                        0L)) : 0L;
                yield new Explanation(base, 0, refusal, status, returnReason);
            }
            case "LOST" -> new Explanation(base, 0, 0, status, returnReason);
            default -> new Explanation(base, 0, base, status, returnReason);
        };
    }

    @SafeVarargs
    private static <T> T firstNonNull(T... values) {
        for (T value : values) {
            if (value != null) {
                return value;
            }
        }
        return null;
    }
}
