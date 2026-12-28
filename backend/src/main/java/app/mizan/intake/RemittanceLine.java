package app.mizan.intake;

import java.time.LocalDate;
import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;

/**
 * A line of a courier or aggregator remittance statement (kind REMITTANCE), in the shape settlement reads
 * (docs/spec/settlement.md section 6.2).
 *
 * @param lineNo              position in the statement
 * @param lineType            PARCEL (one parcel) or ADJUSTMENT (a signed line not tied to one parcel)
 * @param awb                 air waybill as printed (canonical); a PARCEL names an AWB, an order number or both
 * @param orderNumber         PARCEL: the merchant's order number as printed (canonical digits, prefix as printed, e.g.
 *                            {@code 8196} for {@code SB8196}); settlement normalizes it for matching
 * @param carrierCode         aggregator statements: the carrier the line names ({@code LOTUS}, {@code CANAL}); null for
 *                            a courier's own statement
 * @param eventDate           delivery, return or event date of the line ({@code txn_date})
 * @param status              PARCEL: canonical status; null when the layout has no status column
 * @param returnReason        PARCEL with status RETURNED: why, when the file says so
 * @param statusText          the status as printed (canonical), kept for evidence
 * @param currency            ISO 4217 code
 * @param codMinor            COD collected for the parcel (0 when none); negative only for a RETURN_PICKUP, whose
 *                            courier paid the customer's refund out
 * @param fees                fees net of VAT by type, positive = charged, negative = refunded; zero fees are dropped,
 *                            so a layout that prints a zero column and one that omits it give the same line
 * @param vatMinor            VAT on the fees
 * @param netMinor            net payable as printed, signed ({@code amount_minor}); a PARCEL's row identity is
 *                            {@code netMinor = codMinor - sum(fees) - vatMinor}
 * @param weightGrams         charged weight, if printed (kilograms in the file are stored as grams)
 * @param zone                zone code or name as printed, if any
 * @param adjustmentKind      ADJUSTMENT: what it is (required); null for a PARCEL
 * @param adjustmentReference ADJUSTMENT: the claim, credit note or document it cites, as printed, if any
 * @param openItemKey         ADJUSTMENT: the ledger open-item key it settles, when the file or the template states it
 *                            (e.g. a claim-recovery key); null otherwise
 * @param description         free text (an ADJUSTMENT's narration), if any
 */
public record RemittanceLine(
        int lineNo,
        LineType lineType,
        String awb,
        String orderNumber,
        String carrierCode,
        LocalDate eventDate,
        RemittanceStatus status,
        ReturnReason returnReason,
        String statusText,
        String currency,
        long codMinor,
        Map<FeeType, Long> fees,
        long vatMinor,
        long netMinor,
        Integer weightGrams,
        String zone,
        AdjustmentKind adjustmentKind,
        String adjustmentReference,
        String openItemKey,
        String description) implements CanonicalLine {

    public RemittanceLine {
        Lines.requireLineNo(lineNo);
        Objects.requireNonNull(lineType, "lineType");
        if (!StatementKind.REMITTANCE.lineTypes().contains(lineType)) {
            throw new IllegalArgumentException("A remittance line is PARCEL or ADJUSTMENT, not " + lineType);
        }
        if (lineType == LineType.PARCEL) {
            if (awb == null && orderNumber == null) {
                throw new IllegalArgumentException("A PARCEL line names an AWB or an order number");
            }
            if (adjustmentKind != null || adjustmentReference != null || openItemKey != null) {
                throw new IllegalArgumentException("adjustmentKind, adjustmentReference and openItemKey are ADJUSTMENT only");
            }
            if (returnReason != null && status != RemittanceStatus.RETURNED) {
                throw new IllegalArgumentException("returnReason needs status RETURNED, was " + status);
            }
        } else {
            Objects.requireNonNull(adjustmentKind, "adjustmentKind");
            if (status != null || returnReason != null) {
                throw new IllegalArgumentException("An ADJUSTMENT line has no parcel status");
            }
        }
        Lines.requireCurrency(currency);
        if (status != RemittanceStatus.RETURN_PICKUP) {
            // A return pickup's COD is negative: the courier paid the customer's refund out (settlement 6.3).
            Lines.requireNotNegative(codMinor, "codMinor");
        }
        if (weightGrams != null && weightGrams < 0) {
            throw new IllegalArgumentException("weightGrams must not be negative, was " + weightGrams);
        }
        fees = normalize(fees);
    }

    private static Map<FeeType, Long> normalize(Map<FeeType, Long> fees) {
        if (fees == null || fees.isEmpty()) {
            return Map.of();
        }
        EnumMap<FeeType, Long> copy = new EnumMap<>(FeeType.class);
        fees.forEach((type, amount) -> {
            Objects.requireNonNull(type, "fee type");
            if (amount != null && amount != 0) {
                copy.put(type, amount);
            }
        });
        return copy.isEmpty() ? Map.of() : Collections.unmodifiableMap(copy);
    }

    /** Sum of the fees (net of VAT). */
    public long feesTotalMinor() {
        long total = 0;
        for (long amount : fees.values()) {
            total = Math.addExact(total, amount);
        }
        return total;
    }

    /** The fee of one type (0 when the line has none). */
    public long feeMinor(FeeType type) {
        return fees.getOrDefault(type, 0L);
    }

    /** {@code codMinor - fees - vatMinor}: what a PARCEL's net should be (tier 3 row identity). */
    public long identityNetMinor() {
        return Math.subtractExact(Math.subtractExact(codMinor, feesTotalMinor()), vatMinor);
    }

    @Override
    public long amountMinor() {
        return netMinor;
    }

    @Override
    public LocalDate txnDate() {
        return eventDate;
    }

    /** {@code reference}: a PARCEL's order number, an ADJUSTMENT's cited reference. */
    @Override
    public String reference() {
        return lineType == LineType.PARCEL ? orderNumber : adjustmentReference;
    }
}
