package app.mizan.disputes.internal;

import app.mizan.disputes.ExceptionType;
import java.util.Objects;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * Liability rules and the claimable amount (docs/spec/disputes.md 9.2). Pure: the contract's {@code liability} map is
 * resolved per exception type (with {@code DEFAULT} as the fallback) and snapshotted into the exception, so a later
 * contract change never moves a claimable amount.
 */
public final class Liability {

    public static final String FULL_EXPOSURE = "FULL_EXPOSURE";
    public static final String DECLARED_VALUE_CAPPED = "DECLARED_VALUE_CAPPED";
    public static final String FLAT_CAP_BY_WEIGHT = "FLAT_CAP_BY_WEIGHT";
    public static final String VALUE_PLUS_SHIPPING = "VALUE_PLUS_SHIPPING";

    /** Member of the snapshot naming the cap that applied (also for FLAT_CAP_BY_WEIGHT, whose cap depends on weight). */
    public static final String APPLIED_CAP = "appliedCapMinor";

    /**
     * The outcome for one exception.
     *
     * @param rule      the resolved rule object, snapshotted into {@code exception_item.liability_rule} (with
     *                  {@link #APPLIED_CAP} when a cap applied)
     * @param claimable the claimable amount, 0..exposure
     * @param known     false for a rule name this version does not know (claimable = exposure, the job log warns)
     */
    public record Outcome(ObjectNode rule, long claimable, boolean known) {
    }

    private Liability() {
    }

    /** The rule of {@code type} in a contract's liability map: the type's entry, else DEFAULT, else FULL_EXPOSURE. */
    public static ObjectNode resolve(JsonNode liabilityMap, ExceptionType type) {
        Objects.requireNonNull(type, "type");
        if (liabilityMap != null && liabilityMap.isObject()) {
            JsonNode byType = liabilityMap.get(type.name());
            if (byType != null && byType.isObject() && byType.has("rule")) {
                return ((ObjectNode) byType).deepCopy();
            }
            JsonNode fallback = liabilityMap.get("DEFAULT");
            if (fallback != null && fallback.isObject() && fallback.has("rule")) {
                return ((ObjectNode) fallback).deepCopy();
            }
        }
        return fullExposure();
    }

    /** {@code {"rule": "FULL_EXPOSURE"}}. */
    public static ObjectNode fullExposure() {
        ObjectNode rule = JsonNodeFactory.instance.objectNode();
        rule.put("rule", FULL_EXPOSURE);
        return rule;
    }

    /** Applies {@code rule} to an exposure with the producer's evidence (declaredValueMinor, weightGrams, ...). */
    public static Outcome apply(ObjectNode rule, long exposure, JsonNode evidence) {
        ObjectNode snapshot = rule.deepCopy();
        String name = rule.path("rule").asString("");
        JsonNode facts = evidence == null ? JsonNodeFactory.instance.objectNode() : evidence;
        long claimable;
        boolean known = true;
        switch (name) {
            case FULL_EXPOSURE -> claimable = exposure;
            case DECLARED_VALUE_CAPPED -> {
                claimable = exposure;
                if (rule.hasNonNull("capMinor")) {
                    long cap = rule.get("capMinor").asLong();
                    claimable = Math.min(claimable, cap);
                    snapshot.put(APPLIED_CAP, cap);
                }
                if (facts.hasNonNull("declaredValueMinor")) {
                    claimable = Math.min(claimable, facts.get("declaredValueMinor").asLong());
                }
            }
            case FLAT_CAP_BY_WEIGHT -> {
                Long cap = weightCap(rule.path("bands"), facts.hasNonNull("weightGrams")
                        ? facts.get("weightGrams").asLong() : null);
                claimable = cap == null ? exposure : Math.min(exposure, cap);
                if (cap != null) {
                    snapshot.put(APPLIED_CAP, cap);
                }
            }
            case VALUE_PLUS_SHIPPING -> {
                if (facts.hasNonNull("declaredValueMinor") && facts.hasNonNull("shippingMinor")) {
                    claimable = Math.min(exposure,
                            facts.get("declaredValueMinor").asLong() + facts.get("shippingMinor").asLong());
                } else {
                    claimable = exposure;
                }
            }
            default -> {
                claimable = exposure;
                known = false;
            }
        }
        claimable = Math.max(0, Math.min(claimable, exposure));
        return new Outcome(snapshot, claimable, known);
    }

    /** The cap of the snapshot, if the rule has one ({@code ExceptionDto.liabilityCapMinor}). */
    public static Long capOf(JsonNode snapshot) {
        if (snapshot == null) {
            return null;
        }
        if (snapshot.hasNonNull(APPLIED_CAP)) {
            return snapshot.get(APPLIED_CAP).asLong();
        }
        if (snapshot.hasNonNull("capMinor")) {
            return snapshot.get("capMinor").asLong();
        }
        return null;
    }

    /** The rule name of a snapshot. */
    public static String nameOf(JsonNode snapshot) {
        return snapshot == null ? FULL_EXPOSURE : snapshot.path("rule").asString(FULL_EXPOSURE);
    }

    /** The cap of the first band with {@code maxGrams >= weight}; without a weight the smallest cap; null without bands. */
    static Long weightCap(JsonNode bands, Long weightGrams) {
        if (bands == null || !bands.isArray() || bands.isEmpty()) {
            return null;
        }
        Long smallest = null;
        Long chosen = null;
        long chosenMax = Long.MAX_VALUE;
        Long last = null;
        long lastMax = Long.MIN_VALUE;
        for (JsonNode band : bands) {
            if (!band.hasNonNull("capMinor")) {
                continue;
            }
            long cap = band.get("capMinor").asLong();
            long max = band.hasNonNull("maxGrams") ? band.get("maxGrams").asLong() : Long.MAX_VALUE;
            smallest = smallest == null ? cap : Math.min(smallest, cap);
            if (weightGrams != null && max >= weightGrams && max < chosenMax) {
                chosen = cap;
                chosenMax = max;
            }
            if (max > lastMax) {
                last = cap;
                lastMax = max;
            }
        }
        if (weightGrams == null) {
            return smallest;
        }
        return chosen != null ? chosen : last;
    }
}
