package app.mizan.platform.approvals;

import app.mizan.platform.money.Money;
import java.util.Objects;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/**
 * What a module asks the approval engine to open (SPEC 3.1). R2a adds {@code partyId} (the subject's party: the
 * employee of a claim or advance, the vendor of a bill or bank account; the portal fence and the LINE_MANAGER level read
 * it) and {@code category} (policy {@code categories} routing, e.g. PROFESSIONAL_SERVICES bills).
 */
public record OpenApproval(UUID entityId, String subjectType, UUID subjectId, UUID makerId, Money amount,
        String summary, JsonNode payload, UUID partyId, String category) {

    public OpenApproval(UUID entityId, String subjectType, UUID subjectId, UUID makerId, Money amount, String summary,
            JsonNode payload) {
        this(entityId, subjectType, subjectId, makerId, amount, summary, payload, null, null);
    }

    public OpenApproval {
        Objects.requireNonNull(entityId, "entityId");
        Objects.requireNonNull(subjectType, "subjectType");
        Objects.requireNonNull(subjectId, "subjectId");
        Objects.requireNonNull(makerId, "makerId");
        Objects.requireNonNull(summary, "summary");
    }
}
