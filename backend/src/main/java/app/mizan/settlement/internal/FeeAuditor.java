package app.mizan.settlement.internal;

import app.mizan.settlement.ContractTerms;
import app.mizan.settlement.FeeType;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * VAT, rounding and the fee audit of one line (settlement.md 6.6): expected VAT per fee, the printed VAT allocated to
 * the charged fees, the tolerance, FEE_OVERCHARGE per fee type and WEIGHT_BAND_DISPUTE for delivery. Pure.
 */
final class FeeAuditor {

    private FeeAuditor() {
    }

    /** One fee type of a line; {@code expected}/{@code expectedVat} null when unpriced. */
    record FeeCheck(FeeType type, long charged, Long expected, long chargedVat, Long expectedVat) {
    }

    /**
     * An overcharge beyond tolerance. {@code charged}/{@code chargedVat} include WEIGHT_SURCHARGE for DELIVERY.
     * {@code weightBand}: the charge matches a higher weight band (WEIGHT_BAND_DISPUTE instead of FEE_OVERCHARGE).
     */
    record Overcharge(FeeType feeType, boolean weightBand, long charged, long expected, long chargedVat,
            long expectedVat, long toleranceMinor, Integer declaredBand, Integer chargedBand) {

        long exposureMinor() {
            return (charged - expected) + (chargedVat - expectedVat);
        }

        long vatMinor() {
            return chargedVat - expectedVat;
        }
    }

    /** The audit of a line's fees. Totals {@code expectedFees}/{@code expectedVat} are null when any part is unpriced. */
    record Result(Map<FeeType, FeeCheck> fees, List<Overcharge> overcharges, long chargedFeesMinor,
            Long expectedFeesMinor, long chargedVatMinor, Long expectedVatMinor) {

        Result {
            EnumMap<FeeType, FeeCheck> copy = new EnumMap<>(FeeType.class);
            copy.putAll(fees);
            fees = Collections.unmodifiableMap(copy);
            overcharges = List.copyOf(overcharges);
        }

        long chargedVat(FeeType type) {
            FeeCheck check = fees.get(type);
            return check == null ? 0 : check.chargedVat();
        }
    }

    /**
     * Allocates a line's printed VAT to its charged fees: {@code round(fee x rate)} each, the residual on the largest
     * charged fee (ties: {@link FeeType} order). Without a rate every fee gets 0 and the residual takes it all. VAT with
     * no charged fee goes to OTHER.
     */
    static Map<FeeType, Long> allocateVat(Map<FeeType, Long> charged, long printedVat, Integer vatRateBp,
            RoundingMode mode) {
        EnumMap<FeeType, Long> vat = new EnumMap<>(FeeType.class);
        FeeType largest = null;
        long allocated = 0;
        for (FeeType type : FeeType.values()) {
            long fee = charged.getOrDefault(type, 0L);
            if (fee == 0) {
                continue;
            }
            long share = vatRateBp == null ? 0 : FeeSchedule.bp(fee, vatRateBp, mode);
            vat.put(type, share);
            allocated += share;
            if (largest == null || Math.abs(fee) > Math.abs(charged.get(largest))) {
                largest = type;
            }
        }
        long residual = printedVat - allocated;
        if (residual != 0) {
            FeeType target = largest == null ? FeeType.OTHER : largest;
            vat.merge(target, residual, Long::sum);
        }
        return vat;
    }

    /**
     * Audits a line.
     *
     * @param charged       charged fees net of VAT (zeros dropped)
     * @param printedVat    the VAT printed on the line
     * @param expected      expected fees (FeeSchedule.expected); null when the line is unpriced (no contract)
     * @param terms         the pricing contract (null when unpriced)
     * @param vatRateBp     the rate used to allocate the printed VAT (the pricing or the counterparty contract's)
     * @param allocationMode rounding of the allocation
     */
    static Result audit(Map<FeeType, Long> charged, long printedVat, Map<FeeType, Long> expected,
            ContractTerms terms, Integer vatRateBp, RoundingMode allocationMode, String zone, Integer declaredGrams,
            Integer billedGrams) {
        Map<FeeType, Long> chargedVat = allocateVat(charged, printedVat, vatRateBp, allocationMode);
        boolean priced = expected != null && terms != null;
        boolean surchargeWithDelivery = priced && expected.containsKey(FeeType.DELIVERY);
        Set<FeeType> types = EnumSet.noneOf(FeeType.class);
        types.addAll(charged.keySet());
        types.addAll(chargedVat.keySet());
        if (priced) {
            types.addAll(expected.keySet());
        }
        EnumMap<FeeType, FeeCheck> checks = new EnumMap<>(FeeType.class);
        boolean complete = priced;
        long expectedFees = 0;
        long expectedVat = 0;
        RoundingMode mode = FeeSchedule.mode(terms);
        for (FeeType type : types) {
            long fee = charged.getOrDefault(type, 0L);
            long feeVat = chargedVat.getOrDefault(type, 0L);
            Long exp = null;
            Long expVat = null;
            if (priced) {
                if (expected.containsKey(type)) {
                    exp = expected.get(type);
                    if (exp == null) {
                        complete = false;
                    }
                } else if (!(type == FeeType.WEIGHT_SURCHARGE && surchargeWithDelivery)) {
                    exp = 0L;
                }
                if (exp != null) {
                    expVat = FeeSchedule.bp(exp, terms.vatRateBp(), mode);
                    expectedFees += exp;
                    expectedVat += expVat;
                }
            }
            boolean expectedButUnknown = priced && exp == null && expected.containsKey(type);
            boolean shown = fee != 0 || feeVat != 0 || (exp != null && exp != 0) || expectedButUnknown;
            if (shown) {
                checks.put(type, new FeeCheck(type, fee, exp, feeVat, expVat));
            }
        }
        List<Overcharge> overcharges = new ArrayList<>();
        if (priced) {
            for (FeeCheck check : checks.values()) {
                if (check.expected() == null) {
                    continue;
                }
                long fee = check.charged();
                long feeVat = check.chargedVat();
                if (check.type() == FeeType.DELIVERY && surchargeWithDelivery) {
                    fee += charged.getOrDefault(FeeType.WEIGHT_SURCHARGE, 0L);
                    feeVat += chargedVat.getOrDefault(FeeType.WEIGHT_SURCHARGE, 0L);
                }
                long tolerance = FeeSchedule.tolerance(terms, check.expected());
                if (fee - check.expected() <= tolerance) {
                    continue;
                }
                Integer declaredBand = null;
                Integer chargedBand = null;
                boolean weightBand = false;
                if (check.type() == FeeType.DELIVERY) {
                    declaredBand = FeeSchedule.bandIndex(terms, zone, declaredGrams);
                    Integer billedBand = FeeSchedule.bandIndex(terms, zone, billedGrams);
                    List<Long> amounts = FeeSchedule.bandAmounts(terms, zone);
                    if (declaredBand != null) {
                        int matching = amounts.indexOf(fee);
                        if (matching > declaredBand) {
                            chargedBand = matching;
                        } else if (billedBand != null && billedBand > declaredBand) {
                            chargedBand = billedBand;
                        }
                        weightBand = chargedBand != null;
                    }
                }
                overcharges.add(new Overcharge(check.type(), weightBand, fee, check.expected(), feeVat,
                        check.expectedVat(), tolerance, declaredBand, chargedBand));
            }
        }
        long chargedFees = charged.values().stream().mapToLong(Long::longValue).sum();
        return new Result(checks, overcharges, chargedFees, complete ? expectedFees : null, printedVat,
                complete ? expectedVat : null);
    }
}
