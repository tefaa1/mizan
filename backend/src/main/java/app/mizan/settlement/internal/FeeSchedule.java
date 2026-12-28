package app.mizan.settlement.internal;

import app.mizan.settlement.ContractTerms;
import app.mizan.settlement.ContractTerms.RateCardRow;
import app.mizan.settlement.FeeType;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Expected fees of a statement line under a contract (settlement.md 6.5, generator.md 4): delivery by zone and weight
 * band, COD fee on the statement COD clamped to the contract range, return, refusal and aggregator fees, per shipment
 * kind and status. Pure functions; amounts in minor units.
 */
final class FeeSchedule {

    static final String STANDARD = "STANDARD";
    /** Extra-kilogram steps above the largest band count as bands up to this weight (weight-band disputes). */
    static final int MAX_BAND_GRAMS = 30_000;

    private FeeSchedule() {
    }

    /** {@code amount x basisPoints / 10000} rounded in {@code mode} (symmetric for negative amounts). */
    static long bp(long amountMinor, long basisPoints, RoundingMode mode) {
        return BigDecimal.valueOf(amountMinor).multiply(BigDecimal.valueOf(basisPoints))
                .divide(BigDecimal.valueOf(10_000L), 0, mode).longValueExact();
    }

    static RoundingMode mode(ContractTerms terms) {
        return terms == null || terms.rounding() == null ? RoundingMode.HALF_UP : terms.rounding().mode().toJava();
    }

    /** Tolerance for an amount e: {@code max(tolerance.minor, round(|e| x tolerance.bp / 10000))}; 0 without terms. */
    static long tolerance(ContractTerms terms, long amountMinor) {
        if (terms == null || terms.tolerance() == null) {
            return 0;
        }
        return Math.max(terms.tolerance().minor(), bp(Math.abs(amountMinor), terms.tolerance().bp(), mode(terms)));
    }

    /**
     * The zone key of {@code terms.zones} for the first candidate that is a zone key or one of a zone's governorates
     * (compared case-, punctuation- and Arabic-letter-form-insensitively); null when none is.
     */
    static String zone(ContractTerms terms, String... candidates) {
        for (String candidate : candidates) {
            if (candidate == null || candidate.isBlank()) {
                continue;
            }
            String key = candidate.strip().toUpperCase(Locale.ROOT);
            if (terms.zones().containsKey(key)) {
                return key;
            }
            String canonical = canonical(candidate);
            for (Map.Entry<String, List<String>> zone : terms.zones().entrySet()) {
                if (canonical(zone.getKey()).equals(canonical)) {
                    return zone.getKey();
                }
                for (String governorate : zone.getValue()) {
                    if (canonical(governorate).equals(canonical)) {
                        return zone.getKey();
                    }
                }
            }
        }
        return null;
    }

    /** Letters and digits only, lower case, Arabic letter variants folded (alef forms, ya/alef maqsura, ta marbuta). */
    static String canonical(String text) {
        String normalized = Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        StringBuilder out = new StringBuilder(normalized.length());
        normalized.codePoints().forEach(cp -> {
            int c = switch (cp) {
                case 'أ', 'إ', 'آ', 'ٱ' -> 'ا';
                case 'ى', 'ئ' -> 'ي';
                case 'ة' -> 'ه';
                case 'ؤ' -> 'و';
                default -> cp;
            };
            boolean diacritic = (c >= 0x064B && c <= 0x065F) || c == 0x0670 || c == 0x0640;
            if (!diacritic && Character.isLetterOrDigit(c)) {
                out.appendCodePoint(c);
            }
        });
        return out.toString();
    }

    /** The STANDARD DELIVERY bands of a zone, smallest first. */
    static List<RateCardRow> bands(ContractTerms terms, String zone) {
        List<RateCardRow> rows = new ArrayList<>();
        if (terms.rateCard() == null || zone == null) {
            return rows;
        }
        for (RateCardRow row : terms.rateCard()) {
            if (row.zone().equals(zone) && row.feeType() == FeeType.DELIVERY && STANDARD.equals(row.service())) {
                rows.add(row);
            }
        }
        rows.sort(Comparator.comparing(RateCardRow::maxGrams));
        return rows;
    }

    /**
     * Delivery fee for a zone and weight: the first band with {@code maxGrams >= grams}; above the largest band, its
     * amount plus {@code extraKgMinor} for every started kilogram. Null without zone, weight or bands.
     */
    static Long delivery(ContractTerms terms, String zone, Integer grams) {
        List<RateCardRow> rows = bands(terms, zone);
        if (rows.isEmpty() || grams == null) {
            return null;
        }
        for (RateCardRow row : rows) {
            if (grams <= row.maxGrams()) {
                return row.amountMinor();
            }
        }
        RateCardRow largest = rows.getLast();
        long extraKg = Math.ceilDiv(grams - largest.maxGrams(), 1000);
        return largest.amountMinor() + extraKg * terms.extraKgMinor();
    }

    /** The band index of a weight: 0 for the first band; each started kilogram above the largest band is one more. */
    static Integer bandIndex(ContractTerms terms, String zone, Integer grams) {
        List<RateCardRow> rows = bands(terms, zone);
        if (rows.isEmpty() || grams == null) {
            return null;
        }
        for (int i = 0; i < rows.size(); i++) {
            if (grams <= rows.get(i).maxGrams()) {
                return i;
            }
        }
        return rows.size() - 1 + Math.ceilDiv(grams - rows.getLast().maxGrams(), 1000);
    }

    /** Delivery amounts of every band of the zone (extra-kilogram steps up to 30 kg included), by band index. */
    static List<Long> bandAmounts(ContractTerms terms, String zone) {
        List<RateCardRow> rows = bands(terms, zone);
        List<Long> amounts = new ArrayList<>();
        rows.forEach(row -> amounts.add(row.amountMinor()));
        if (!rows.isEmpty()) {
            RateCardRow largest = rows.getLast();
            int steps = Math.max(0, Math.ceilDiv(MAX_BAND_GRAMS - largest.maxGrams(), 1000));
            for (int k = 1; k <= steps; k++) {
                amounts.add(largest.amountMinor() + k * terms.extraKgMinor());
            }
        }
        return amounts;
    }

    /** COD fee on the statement COD: 0 when nothing positive is collected, else the rate clamped to [min, max]. */
    static long codFee(ContractTerms terms, long codMinor) {
        if (codMinor <= 0) {
            return 0;
        }
        long fee = bp(codMinor, terms.codFee().rateBp(), mode(terms));
        return Math.min(terms.codFee().maxMinor(), Math.max(terms.codFee().minMinor(), fee));
    }

    /**
     * The fees a line should carry (settlement.md 6.5), by type; a null amount is expected but not computable (DELIVERY
     * without a known zone or weight). FORWARD lines follow the status; EXCHANGE, RETURN_PICKUP and CASH_COLLECTION
     * their kind. {@code aggregatorFeeMinor} (non-null for an aggregator's line) adds OTHER.
     */
    static Map<FeeType, Long> expected(ContractTerms terms, Long aggregatorFeeMinor, String kind, String status,
            String returnReason, String zone, Integer grams, long codMinor) {
        EnumMap<FeeType, Long> fees = new EnumMap<>(FeeType.class);
        Long delivery = delivery(terms, zone, grams);
        long cod = codFee(terms, codMinor);
        switch (kind == null ? "FORWARD" : kind) {
            case "EXCHANGE" -> {
                fees.put(FeeType.DELIVERY, delivery);
                fees.put(FeeType.COD_COLLECTION, cod);
                fees.put(FeeType.RETURN, terms.returnFeeMinor());
            }
            case "RETURN_PICKUP" -> fees.put(FeeType.RETURN, terms.returnFeeMinor());
            case "CASH_COLLECTION" -> {
                fees.put(FeeType.DELIVERY, delivery);
                fees.put(FeeType.COD_COLLECTION, cod);
            }
            default -> {
                fees.put(FeeType.DELIVERY, delivery);
                switch (status == null ? "DELIVERED" : status) {
                    case "PARTIALLY_DELIVERED" -> {
                        fees.put(FeeType.COD_COLLECTION, cod);
                        fees.put(FeeType.RETURN, terms.returnFeeMinor());
                    }
                    case "RETURNED" -> {
                        if ("REFUSED".equals(returnReason)) {
                            fees.put(FeeType.REFUSAL, terms.refusalFee().merchantMinor());
                        } else {
                            fees.put(FeeType.RETURN, terms.returnFeeMinor());
                        }
                        fees.put(FeeType.COD_COLLECTION, cod);
                    }
                    case "LOST" -> {
                        // the outbound leg only
                    }
                    default -> fees.put(FeeType.COD_COLLECTION, cod);
                }
            }
        }
        if (aggregatorFeeMinor != null) {
            fees.put(FeeType.OTHER, aggregatorFeeMinor);
        }
        return fees;
    }
}
