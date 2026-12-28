package app.mizan.seed.generator;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * A provider contract read from {@code seed/contracts/<code>.json} (the SPEC 5.5a terms object) plus the fee rules of
 * docs/spec/generator.md section 4: delivery from the rate card by zone and weight band, COD fee on the collected
 * amount clamped to [min, max], return or refusal fee where they apply, VAT at {@code vatRateBp} on each fee, every
 * amount rounded HALF_UP on its own (rounding level LINE).
 */
public record Contract(
        String code,
        JsonNode terms,
        Map<String, List<String>> zones,
        List<RateCardRow> rateCard,
        long extraKgMinor,
        long codRateBp,
        long codMinMinor,
        long codMaxMinor,
        long returnFeeMinor,
        long refusalMerchantMinor,
        long refusalCustomerMinor,
        long aggregatorFeeMinor,
        long vatRateBp,
        long toleranceMinor,
        int expectedLagBd,
        int graceBd,
        Map<String, Integer> claimWindowsBd,
        int responseTimeBd) {

    public static final List<String> CODES = List.of("SWIFT", "NILE", "LOTUS", "CANAL", "SHIPHUB");

    public record RateCardRow(String zone, int maxGrams, String service, String feeType, long amountMinor) {
    }

    /** Loads the five seed contracts in {@link #CODES} order. */
    public static Map<String, Contract> loadAll() {
        Map<String, Contract> all = new LinkedHashMap<>();
        for (String code : CODES) {
            all.put(code, load(code));
        }
        return all;
    }

    public static Contract load(String code) {
        String path = "/seed/contracts/" + code + ".json";
        try (InputStream in = Contract.class.getResourceAsStream(path)) {
            if (in == null) {
                throw new IllegalStateException("missing contract resource " + path);
            }
            return parse(code, JsonMapper.builder().build().readTree(in));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static Contract parse(String code, JsonNode t) {
        Map<String, List<String>> zones = new LinkedHashMap<>();
        for (Map.Entry<String, JsonNode> z : t.get("zones").properties()) {
            List<String> names = new ArrayList<>();
            z.getValue().forEach(n -> names.add(n.asString()));
            zones.put(z.getKey(), List.copyOf(names));
        }
        List<RateCardRow> rows = new ArrayList<>();
        for (JsonNode r : t.get("rateCard")) {
            rows.add(new RateCardRow(r.get("zone").asString(), r.get("maxGrams").asInt(), r.get("service").asString(),
                    r.get("feeType").asString(), r.get("amountMinor").asLong()));
        }
        rows.sort(Comparator.comparing(RateCardRow::zone).thenComparingInt(RateCardRow::maxGrams));
        Map<String, Integer> windows = new LinkedHashMap<>();
        for (Map.Entry<String, JsonNode> w : t.get("claimWindowsBd").properties()) {
            windows.put(w.getKey(), w.getValue().asInt());
        }
        JsonNode cod = t.get("codFee");
        JsonNode refusal = t.get("refusalFee");
        return new Contract(code, t, Map.copyOf(zones), List.copyOf(rows), t.get("extraKgMinor").asLong(),
                cod.get("rateBp").asLong(), cod.get("minMinor").asLong(), cod.get("maxMinor").asLong(),
                t.get("returnFeeMinor").asLong(), refusal.get("merchantMinor").asLong(),
                refusal.get("customerMinor").asLong(), t.path("aggregatorFeeMinor").asLong(0),
                t.get("vatRateBp").asLong(), t.get("tolerance").get("minor").asLong(),
                t.get("lag").get("expectedBd").asInt(), t.get("lag").get("graceBd").asInt(), Map.copyOf(windows),
                t.get("responseTimeBd").asInt());
    }

    /** The zone whose governorate list contains the governorate (exact, case-sensitive). */
    public String zoneOf(String governorate) {
        for (Map.Entry<String, List<String>> z : zones.entrySet()) {
            if (z.getValue().contains(governorate)) {
                return z.getKey();
            }
        }
        throw new IllegalArgumentException(code + ": no zone for governorate " + governorate);
    }

    /**
     * Delivery fee (net of VAT) for a zone and declared weight: the first STANDARD DELIVERY row of the zone whose
     * {@code maxGrams} is at least the weight; above the largest band, that band's amount plus {@code extraKgMinor}
     * for every started kilogram above it.
     */
    public long deliveryFee(String zone, int grams) {
        RateCardRow largest = null;
        for (RateCardRow r : rateCard) {
            if (!r.zone().equals(zone) || !r.feeType().equals("DELIVERY") || !r.service().equals("STANDARD")) {
                continue;
            }
            if (grams <= r.maxGrams()) {
                return r.amountMinor();
            }
            largest = r;
        }
        if (largest == null) {
            throw new IllegalArgumentException(code + ": no rate card for zone " + zone);
        }
        int extraKg = (grams - largest.maxGrams() + 999) / 1000;
        return largest.amountMinor() + extraKg * extraKgMinor;
    }

    /** The weight band (maxGrams of the matching rate-card row) a declared weight falls in, or -1 above the bands. */
    public int weightBand(String zone, int grams) {
        for (RateCardRow r : rateCard) {
            if (r.zone().equals(zone) && r.feeType().equals("DELIVERY") && grams <= r.maxGrams()) {
                return r.maxGrams();
            }
        }
        return -1;
    }

    /** COD fee on a collected amount: rateBp HALF_UP, clamped to [min, max]; zero when nothing positive is collected. */
    public long codFee(long collectedMinor) {
        if (collectedMinor <= 0 || codRateBp == 0) {
            return 0;
        }
        long fee = Amounts.bp(collectedMinor, codRateBp);
        return Math.min(codMaxMinor, Math.max(codMinMinor, fee));
    }

    /** VAT on one fee amount, HALF_UP. */
    public long vat(long feeNetMinor) {
        return Amounts.bp(feeNetMinor, vatRateBp);
    }

    /** The liability rule JSON for an exception type (falls back to DEFAULT). */
    public JsonNode liabilityFor(String exceptionType) {
        JsonNode l = terms.get("liability");
        return l.has(exceptionType) ? l.get(exceptionType) : l.get("DEFAULT");
    }

    /** Claimable amount for an exposure under the liability rule of the exception type. */
    public long claimable(String exceptionType, long exposureMinor) {
        JsonNode rule = liabilityFor(exceptionType);
        if ("DECLARED_VALUE_CAPPED".equals(rule.get("rule").asString())) {
            return Math.min(exposureMinor, rule.get("capMinor").asLong());
        }
        return exposureMinor;
    }
}
