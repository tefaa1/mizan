package app.mizan.platform.approvals;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import tools.jackson.databind.JsonNode;

/**
 * The rules JSON of an approval policy (SPEC 3.1, extended by r2a 7.6 and 9.3): ordered levels with a permission and an
 * optional {@code maxAmountMinor}; a level applies when the amount exceeds the previous level's maximum. R2a adds:
 * level {@code kind} {@code PERMISSION} (default), {@code LINE_MANAGER} (decided by the subject party's manager, with
 * {@code fallbackPermission}; never the last level) or {@code VERIFY} (needs {@code evidence} members in the decision);
 * level or policy {@code stepUp}; {@code categories} (per-category level lists); {@code reminders}.
 */
public record ApprovalRules(List<Level> levels, Long autoApproveCeilingMinor, boolean stepUp,
        Map<String, List<Level>> categories, Reminders reminders) {

    public static final String PERMISSION = "PERMISSION";
    public static final String LINE_MANAGER = "LINE_MANAGER";
    public static final String VERIFY = "VERIFY";

    public record Level(int level, String permission, Long maxAmountMinor, String kind, String fallbackPermission,
            List<String> evidence, boolean stepUp) {

        public Level(int level, String permission, Long maxAmountMinor) {
            this(level, permission, maxAmountMinor, PERMISSION, null, List.of(), false);
        }

        public Level {
            kind = kind == null ? PERMISSION : kind;
            evidence = evidence == null ? List.of() : List.copyOf(evidence);
        }

        public boolean lineManager() {
            return LINE_MANAGER.equals(kind);
        }

        public boolean verify() {
            return VERIFY.equals(kind);
        }
    }

    public record Reminders(int remindAfterBusinessDays, int escalateAfterBusinessDays, String escalateToPermission) {
    }

    public ApprovalRules(List<Level> levels, Long autoApproveCeilingMinor) {
        this(levels, autoApproveCeilingMinor, false, Map.of(), null);
    }

    public ApprovalRules {
        levels = validated(levels);
        categories = categories == null ? Map.of() : Map.copyOf(categories);
    }

    private static List<Level> validated(List<Level> levels) {
        List<Level> sorted = levels.stream().sorted(Comparator.comparingInt(Level::level)).toList();
        if (sorted.isEmpty()) {
            throw new IllegalArgumentException("An approval policy needs at least one level");
        }
        for (int i = 0; i < sorted.size(); i++) {
            if (sorted.get(i).level() != i + 1) {
                throw new IllegalArgumentException("Approval levels must be numbered 1.." + sorted.size());
            }
        }
        if (sorted.getLast().lineManager()) {
            throw new IllegalArgumentException("line_manager_level_last: a LINE_MANAGER level is never the last level");
        }
        return sorted;
    }

    public static ApprovalRules parse(JsonNode rules) {
        JsonNode levelNodes = rules == null ? null : rules.get("levels");
        if (levelNodes == null || !levelNodes.isArray()) {
            throw new IllegalArgumentException("Approval policy rules need a levels array");
        }
        Map<String, List<Level>> categories = new LinkedHashMap<>();
        JsonNode categoryNodes = rules.get("categories");
        if (categoryNodes != null && categoryNodes.isObject()) {
            for (Map.Entry<String, JsonNode> entry : categoryNodes.properties()) {
                JsonNode list = entry.getValue().isArray() ? entry.getValue() : entry.getValue().get("levels");
                if (list != null && list.isArray()) {
                    categories.put(entry.getKey(), validated(levels(list)));
                }
            }
        }
        JsonNode ceiling = rules.get("autoApproveCeilingMinor");
        JsonNode reminders = rules.get("reminders");
        Reminders parsedReminders = reminders == null || !reminders.isObject() ? null
                : new Reminders(reminders.path("remindAfterBusinessDays").asInt(0),
                        reminders.path("escalateAfterBusinessDays").asInt(0),
                        text(reminders.get("escalateToPermission")));
        return new ApprovalRules(levels(levelNodes), ceiling == null || ceiling.isNull() ? null : ceiling.asLong(),
                rules.path("stepUp").asBoolean(false), categories, parsedReminders);
    }

    private static List<Level> levels(JsonNode levelNodes) {
        List<Level> levels = new ArrayList<>();
        for (JsonNode node : levelNodes) {
            JsonNode max = node.get("maxAmountMinor");
            List<String> evidence = new ArrayList<>();
            JsonNode evidenceNode = node.get("evidence");
            if (evidenceNode != null && evidenceNode.isArray()) {
                evidenceNode.forEach(e -> evidence.add(e.asString()));
            }
            levels.add(new Level(node.path("level").asInt(), text(node.get("permission")),
                    max == null || max.isNull() ? null : max.asLong(), text(node.get("kind")),
                    text(node.get("fallbackPermission")), evidence, node.path("stepUp").asBoolean(false)));
        }
        return levels;
    }

    private static String text(JsonNode node) {
        return node == null || node.isNull() ? null : node.asString();
    }

    /** The rules a request of {@code category} follows: the category's levels when the policy has them. */
    public ApprovalRules forCategory(String category) {
        if (category == null || !categories.containsKey(category)) {
            return this;
        }
        return new ApprovalRules(categories.get(category), autoApproveCeilingMinor, stepUp, Map.of(), reminders);
    }

    /**
     * The levels a request of this amount needs. Levels without an amount maximum always apply up to themselves; a null
     * amount takes every level up to the first without a maximum (R1 rule); VERIFY and LINE_MANAGER levels never stop
     * the walk on their own when they have no maximum and are followed by more levels.
     */
    public List<Level> requiredLevels(Long amountMinor) {
        List<Level> required = new ArrayList<>();
        for (int i = 0; i < levels.size(); i++) {
            Level level = levels.get(i);
            required.add(level);
            Long max = level.maxAmountMinor();
            boolean special = !PERMISSION.equals(level.kind()) && i < levels.size() - 1;
            if (special && (max == null || LINE_MANAGER.equals(level.kind()))) {
                continue;
            }
            if (amountMinor == null || max == null || amountMinor <= max) {
                break;
            }
        }
        return List.copyOf(required);
    }

    public boolean autoApproves(Long amountMinor) {
        return autoApproveCeilingMinor != null && amountMinor != null && amountMinor <= autoApproveCeilingMinor;
    }

    public Optional<Level> level(int number) {
        return number >= 1 && number <= levels.size() ? Optional.of(levels.get(number - 1)) : Optional.empty();
    }
}
