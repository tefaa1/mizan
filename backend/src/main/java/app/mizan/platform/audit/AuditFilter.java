package app.mizan.platform.audit;

import java.util.Locale;

/**
 * Optional filters for reading the audit trail; {@code null} or blank means "any". {@code actorKind} is matched
 * case-insensitively ({@code ai} finds {@code AI}).
 */
public record AuditFilter(String entityType, String entityId, String action, String actorKind) {

    public AuditFilter {
        if (actorKind != null) {
            actorKind = actorKind.strip().toUpperCase(Locale.ROOT);
        }
    }

    public static AuditFilter all() {
        return new AuditFilter(null, null, null, null);
    }

    public static AuditFilter forEntity(String entityType, String entityId) {
        return new AuditFilter(entityType, entityId, null, null);
    }
}
