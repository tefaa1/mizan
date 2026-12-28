package app.mizan.close.internal;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The close template (docs/spec/r2b.md 4.8): {@code close/templates/EG-v1.json}, or the entity's override in
 * {@code settings.closeTemplate} (same JSON).
 */
@Component
class CloseTemplate {

    static final String RESOURCE = "close/templates/EG-v1.json";
    static final Set<String> CHECK_KEYS = Set.of("bank_reconciled", "events_posted", "suspense_zero",
            "no_unverified_statements", "cash_at_courier_aged", "open_items_tie", "ap_advances_tie",
            "journals_numbered", "fee_vat_pending", "output_coverage", "inventory_true_up", "trial_balance");
    static final Set<String> PROCEDURES = Set.of("ACCRUALS", "FX_REVALUATION", "INVENTORY_TRUE_UP");

    /** One template task. */
    record Task(int ordinal, String taskKey, String kind, String checkKey, String procedure, String nameEn,
            String nameAr, boolean required, String severity, int dueBd, String ownerRole) {
    }

    private final List<Task> standard;

    CloseTemplate(JsonMapper json) {
        try (InputStream in = new ClassPathResource(RESOURCE).getInputStream()) {
            standard = parse(json.readTree(in));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The template for an entity: its {@code closeTemplate} setting when present, else EG-v1. */
    List<Task> forSettings(JsonNode settings) {
        JsonNode override = settings == null ? null : settings.get("closeTemplate");
        return override != null && override.isObject() ? parse(override) : standard;
    }

    List<Task> standard() {
        return standard;
    }

    static List<Task> parse(JsonNode root) {
        List<Task> tasks = new ArrayList<>();
        for (JsonNode t : root.path("tasks")) {
            String kind = t.path("kind").asString();
            String checkKey = "CHECK".equals(kind) ? t.path("checkKey").asString() : null;
            String procedure = "PROCEDURE".equals(kind) ? t.path("procedure").asString() : null;
            if (checkKey != null && !CHECK_KEYS.contains(checkKey)) {
                throw new IllegalArgumentException("unknown check key " + checkKey);
            }
            if (procedure != null && !PROCEDURES.contains(procedure)) {
                throw new IllegalArgumentException("unknown procedure " + procedure);
            }
            tasks.add(new Task(t.path("ordinal").asInt(), t.path("taskKey").asString(), kind, checkKey, procedure,
                    t.path("nameEn").asString(), t.path("nameAr").asString(), t.path("required").asBoolean(),
                    t.path("severity").asString(), t.path("dueBd").asInt(), t.path("ownerRole").asString()));
        }
        return List.copyOf(tasks);
    }
}
