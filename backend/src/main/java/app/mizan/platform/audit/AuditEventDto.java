package app.mizan.platform.audit;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * One audit trail entry as the API returns it. {@code entityType}/{@code entityId} name the audited subject (e.g.
 * {@code claim} and its id); {@code legalEntityId} is the legal entity the event belongs to (null for tenant-wide
 * events). {@code actorName} is the display name of {@code actorUserId} when the actor is a user of the same tenant,
 * otherwise {@code null}; {@code actorRole} the role(s) the user acted in.
 */
public record AuditEventDto(
        UUID id,
        Instant at,
        UUID actorUserId,
        String actorName,
        String actorKind,
        String actorRole,
        String action,
        String entityType,
        String entityId,
        UUID legalEntityId,
        String summary,
        Map<String, Object> data,
        UUID correlationId) {
}
