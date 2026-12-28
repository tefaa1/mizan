package app.mizan.close.internal;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/**
 * One auto-check of the close checklist (docs/spec/r2b.md 3.3). Each implementation is one Spring bean whose SQL is one
 * string, so SqlContractTest scans it.
 */
interface CloseCheck {

    /** The {@code check_key}. */
    String key();

    Outcome run(Context context);

    /** The period being checked; {@code pe} = {@code periodEnd}. */
    record Context(UUID tenantId, UUID entityId, String entityCode, String countryPack, UUID calendarId,
            UUID periodId, String periodCode, LocalDate periodStart, LocalDate periodEnd, LocalDate today,
            JsonNode settings) {

        int setting(String name, int fallback) {
            JsonNode node = settings == null ? null : settings.path("close").path(name);
            return node == null || !node.isNumber() ? fallback : node.asInt();
        }
    }

    /** One evidence row: {@code kind} is BANK_LINE, STATEMENT, OPEN_ITEM, BUSINESS_EVENT, JOURNAL, ACCOUNT, ... */
    record Evidence(String kind, String id, String label, Long amountMinor) {
    }

    /** {@code status} is PASS, FAIL, WARN, PENDING or NOT_APPLICABLE. */
    record Outcome(String status, long violations, List<Evidence> evidence) {

        static final int MAX_EVIDENCE = 50;

        public Outcome {
            evidence = evidence == null ? List.of()
                    : List.copyOf(evidence.size() > MAX_EVIDENCE ? evidence.subList(0, MAX_EVIDENCE) : evidence);
        }

        static Outcome of(long violations, List<Evidence> evidence) {
            return new Outcome(violations == 0 ? "PASS" : "FAIL", violations, evidence);
        }

        static Outcome notApplicable() {
            return new Outcome("NOT_APPLICABLE", 0, List.of());
        }

        static Outcome pending() {
            return new Outcome("PENDING", 0, List.of());
        }

        boolean passes() {
            return "PASS".equals(status) || "NOT_APPLICABLE".equals(status);
        }
    }
}
