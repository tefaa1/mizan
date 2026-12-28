package app.mizan.commerce.sync;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * The two JSON histories of a shipment (docs/spec/commerce.md 3.5, 7.3): the courier timeline ({@code status_history})
 * and the COD history ({@code cod_history}), their JSON shape, the derivation of {@code STATUS_EVENT} COD entries, the
 * expected COD (the Java twin of {@code v_shipment.expected_cod_minor}) and the completeness check of 8.4. Pure.
 */
public final class History {

    /** Source of a COD entry derived from a status event's {@code codAmountMinor}. */
    public static final String STATUS_EVENT = "STATUS_EVENT";

    private History() {
    }

    /** One quantity line of a courier event ({@code lines[]} or {@code returnedLines[]}). */
    public record QtyLine(String sku, int quantity, Integer deliveredQuantity) {
    }

    /**
     * One courier status event as received. {@code applied = false} marks a late or contradicting event;
     * {@code rejected} names the reason of a contradiction (null for an applied or late event). The final-event members
     * (collected COD, refusal fee, return reason, quantities) are kept so the amounts can be priced later (8.4).
     */
    public record StatusEntry(int seq, String status, Instant occurredAt, Long codAmountMinor, String providerEventId,
            boolean applied, String rejected, Long collectedCodMinor, Long refusalFeeMinor, String returnReason,
            List<QtyLine> lines, List<QtyLine> returnedLines) {

        public StatusEntry {
            Objects.requireNonNull(status, "status");
            Objects.requireNonNull(occurredAt, "occurredAt");
            lines = lines == null ? List.of() : List.copyOf(lines);
            returnedLines = returnedLines == null ? List.of() : List.copyOf(returnedLines);
        }

        StatusEntry withApplied(boolean value, String reason) {
            return new StatusEntry(seq, status, occurredAt, codAmountMinor, providerEventId, value, reason,
                    collectedCodMinor, refusalFeeMinor, returnReason, lines, returnedLines);
        }
    }

    /** One COD history entry ({@code v_cod_change} row). */
    public record CodEntry(int seq, String source, long oldMinor, long newMinor, Instant changedAt, String reason,
            String providerEventId) {

        public boolean derived() {
            return STATUS_EVENT.equals(source);
        }
    }

    // --- derivation -------------------------------------------------------------------------------------------------

    /**
     * The COD history with its {@code STATUS_EVENT} entries rebuilt from the status events (7.3): walking the status
     * events in sequence order, an event whose {@code codAmountMinor} differs from the COD in effect before it adds a
     * derived entry. Order-independent: the result depends only on the sets of entries.
     */
    public static List<CodEntry> rebuild(Long initialCodMinor, List<CodEntry> history, List<StatusEntry> statuses) {
        List<CodEntry> result = new ArrayList<>(history.stream().filter(e -> !e.derived()).toList());
        result.sort(Comparator.comparingInt(CodEntry::seq));
        List<StatusEntry> ordered = new ArrayList<>(statuses.stream()
                .filter(s -> s.rejected() == null && s.codAmountMinor() != null).toList());
        ordered.sort(Comparator.comparingInt(StatusEntry::seq));
        for (StatusEntry status : ordered) {
            Long inEffect = codInEffect(initialCodMinor, result, status.seq());
            if (inEffect == null) {
                continue;
            }
            if (inEffect.longValue() != status.codAmountMinor()) {
                result.add(new CodEntry(status.seq(), STATUS_EVENT, inEffect, status.codAmountMinor(),
                        status.occurredAt(), null, status.providerEventId()));
                result.sort(Comparator.comparingInt(CodEntry::seq));
            }
        }
        return List.copyOf(result);
    }

    /** {@code newMinor} of the last entry before sequence {@code seq}, else the initial COD. */
    public static Long codInEffect(Long initialCodMinor, List<CodEntry> history, int seq) {
        Long value = initialCodMinor;
        int best = Integer.MIN_VALUE;
        for (CodEntry entry : history) {
            if (entry.seq() < seq && entry.seq() > best) {
                best = entry.seq();
                value = entry.newMinor();
            }
        }
        return value;
    }

    /** True when the entry counts as before out-for-delivery (view rule of docs/spec/commerce.md 4.1). */
    public static boolean beforeOutForDelivery(int seq, Integer ofdSequence, Integer finalSequence) {
        if (ofdSequence != null) {
            return seq <= ofdSequence;
        }
        if (finalSequence != null) {
            return seq < finalSequence;
        }
        return true;
    }

    /** The expected COD: the last entry before out-for-delivery, else the initial COD (twin of the view column). */
    public static Long expectedCod(Long initialCodMinor, List<CodEntry> history, Integer ofdSequence,
            Integer finalSequence) {
        Long value = initialCodMinor;
        int best = Integer.MIN_VALUE;
        for (CodEntry entry : history) {
            if (beforeOutForDelivery(entry.seq(), ofdSequence, finalSequence) && entry.seq() > best) {
                best = entry.seq();
                value = entry.newMinor();
            }
        }
        return value;
    }

    /** The sequences 1..finalSequence that neither a status event nor an explicit COD change has delivered yet. */
    public static List<Integer> missingSequences(int finalSequence, List<StatusEntry> statuses, List<CodEntry> cod) {
        Set<Integer> seen = new HashSet<>();
        statuses.forEach(s -> seen.add(s.seq()));
        cod.stream().filter(c -> !c.derived()).forEach(c -> seen.add(c.seq()));
        List<Integer> missing = new ArrayList<>();
        for (int seq = 1; seq <= finalSequence; seq++) {
            if (!seen.contains(seq)) {
                missing.add(seq);
            }
        }
        return missing;
    }

    // --- JSON -------------------------------------------------------------------------------------------------------

    private static final JsonNodeFactory NODES = JsonNodeFactory.instance;

    public static ArrayNode statusJson(List<StatusEntry> entries) {
        ArrayNode array = NODES.arrayNode();
        entries.stream().sorted(Comparator.comparingInt(StatusEntry::seq)).forEach(e -> {
            ObjectNode n = array.addObject();
            n.put("seq", e.seq());
            n.put("status", e.status());
            n.put("occurredAt", e.occurredAt().toString());
            putLong(n, "codAmountMinor", e.codAmountMinor());
            putText(n, "providerEventId", e.providerEventId());
            n.put("applied", e.applied());
            if (e.rejected() != null) {
                n.put("rejected", e.rejected());
            }
            if (e.collectedCodMinor() != null) {
                n.put("collectedCodMinor", e.collectedCodMinor());
            }
            if (e.refusalFeeMinor() != null) {
                n.put("refusalFeeMinor", e.refusalFeeMinor());
            }
            if (e.returnReason() != null) {
                n.put("returnReason", e.returnReason());
            }
            if (!e.lines().isEmpty()) {
                n.set("lines", qtyJson(e.lines()));
            }
            if (!e.returnedLines().isEmpty()) {
                n.set("returnedLines", qtyJson(e.returnedLines()));
            }
        });
        return array;
    }

    public static ArrayNode codJson(List<CodEntry> entries) {
        ArrayNode array = NODES.arrayNode();
        entries.stream().sorted(Comparator.comparingInt(CodEntry::seq)).forEach(e -> {
            ObjectNode n = array.addObject();
            n.put("seq", e.seq());
            n.put("source", e.source());
            n.put("oldMinor", e.oldMinor());
            n.put("newMinor", e.newMinor());
            n.put("changedAt", e.changedAt().toString());
            putText(n, "reason", e.reason());
            putText(n, "providerEventId", e.providerEventId());
        });
        return array;
    }

    public static List<StatusEntry> statusFrom(JsonNode array) {
        List<StatusEntry> out = new ArrayList<>();
        if (array == null || !array.isArray()) {
            return out;
        }
        for (JsonNode n : array) {
            out.add(new StatusEntry(n.path("seq").asInt(), n.path("status").asString(),
                    Instant.parse(n.path("occurredAt").asString()), longOrNull(n, "codAmountMinor"),
                    textOrNull(n, "providerEventId"), n.path("applied").asBoolean(false), textOrNull(n, "rejected"),
                    longOrNull(n, "collectedCodMinor"), longOrNull(n, "refusalFeeMinor"),
                    textOrNull(n, "returnReason"), qtyFrom(n.get("lines")), qtyFrom(n.get("returnedLines"))));
        }
        return out;
    }

    public static List<CodEntry> codFrom(JsonNode array) {
        List<CodEntry> out = new ArrayList<>();
        if (array == null || !array.isArray()) {
            return out;
        }
        for (JsonNode n : array) {
            out.add(new CodEntry(n.path("seq").asInt(), n.path("source").asString(), n.path("oldMinor").asLong(),
                    n.path("newMinor").asLong(), Instant.parse(n.path("changedAt").asString()),
                    textOrNull(n, "reason"), textOrNull(n, "providerEventId")));
        }
        return out;
    }

    private static ArrayNode qtyJson(List<QtyLine> lines) {
        ArrayNode array = NODES.arrayNode();
        for (QtyLine l : lines) {
            ObjectNode n = array.addObject();
            n.put("sku", l.sku());
            n.put("quantity", l.quantity());
            if (l.deliveredQuantity() != null) {
                n.put("deliveredQuantity", l.deliveredQuantity());
            }
        }
        return array;
    }

    private static List<QtyLine> qtyFrom(JsonNode array) {
        List<QtyLine> out = new ArrayList<>();
        if (array == null || !array.isArray()) {
            return out;
        }
        for (JsonNode n : array) {
            JsonNode d = n.get("deliveredQuantity");
            out.add(new QtyLine(n.path("sku").asString(), n.path("quantity").asInt(),
                    d == null || d.isNull() ? null : d.asInt()));
        }
        return out;
    }

    private static void putLong(ObjectNode n, String name, Long value) {
        if (value == null) {
            n.putNull(name);
        } else {
            n.put(name, value);
        }
    }

    private static void putText(ObjectNode n, String name, String value) {
        if (value == null) {
            n.putNull(name);
        } else {
            n.put(name, value);
        }
    }

    private static Long longOrNull(JsonNode n, String name) {
        JsonNode v = n.get(name);
        return v == null || v.isNull() ? null : v.asLong();
    }

    private static String textOrNull(JsonNode n, String name) {
        JsonNode v = n.get(name);
        return v == null || v.isNull() ? null : v.asString();
    }
}
