package app.mizan.platform.audit;

import java.util.Map;
import java.util.UUID;

/**
 * Append-only audit trail of the current tenant (SPEC 2.7). Record every state transition and every decision, in the
 * same transaction as the change: entries commit or roll back with what they describe. Actions are {@code module.verb}
 * ({@code golive.approved}, {@code match.approved}, {@code claim.submitted}).
 *
 * <p>{@code entityType}/{@code entityId} name what the event is about (the audited subject, stored as
 * {@code subject_type}/{@code subject_id}, e.g. {@code "claim"} and the claim id). The legal entity the event belongs
 * to is a separate, optional column ({@code audit_event.entity_id}): pass it with {@link #recordForEntity} for
 * entity-owned subjects. Entries are stamped with real time, never the business date; the database refuses UPDATE and
 * DELETE for the application role.
 */
public interface AuditLog {

    /** Records an action of the current actor (the signed-in user, else the system) as a tenant-wide event. */
    void record(String action, String entityType, String entityId, String summary, Map<String, ?> data);

    /** Records an action of an explicit actor, e.g. {@link Actor#rule()} or {@link Actor#ai()}, as a tenant-wide event. */
    void record(Actor actor, String action, String entityType, String entityId, String summary, Map<String, ?> data);

    /** Records an action of the current actor that belongs to the legal entity {@code legalEntityId}. */
    void recordForEntity(UUID legalEntityId, String action, String entityType, String entityId, String summary,
            Map<String, ?> data);

    /** Records an action of an explicit actor that belongs to the legal entity {@code legalEntityId}. */
    void recordForEntity(UUID legalEntityId, Actor actor, String action, String entityType, String entityId,
            String summary, Map<String, ?> data);
}
