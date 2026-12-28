package app.mizan.platform.audit;

import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Who performed an action: a signed-in user ({@code HUMAN}), a deterministic business rule ({@code RULE}), a model
 * proposal ({@code AI}) or the platform itself ({@code SYSTEM}). {@code userId} is required for {@code HUMAN} and
 * optional otherwise (for example the user on whose behalf a rule ran). {@code role} is the role (or comma-separated
 * roles) the user acted in, stored as {@code audit_event.actor_role}; null when unknown.
 */
public record Actor(UUID userId, String kind, String role) {

    public static final String HUMAN = "HUMAN";
    public static final String RULE = "RULE";
    public static final String AI = "AI";
    public static final String SYSTEM = "SYSTEM";

    private static final Set<String> KINDS = Set.of(HUMAN, RULE, AI, SYSTEM);

    public Actor {
        Objects.requireNonNull(kind, "kind");
        if (!KINDS.contains(kind)) {
            throw new IllegalArgumentException("Unknown actor kind " + kind + "; expected one of " + KINDS);
        }
        if (HUMAN.equals(kind) && userId == null) {
            throw new IllegalArgumentException("A HUMAN actor needs a user id");
        }
        if (role != null && role.isBlank()) {
            role = null;
        }
    }

    /** An actor without a role. */
    public Actor(UUID userId, String kind) {
        this(userId, kind, null);
    }

    public static Actor human(UUID userId) {
        return new Actor(userId, HUMAN, null);
    }

    /** A user acting in {@code role} (e.g. {@code finance_manager}). */
    public static Actor human(UUID userId, String role) {
        return new Actor(userId, HUMAN, role);
    }

    public static Actor rule() {
        return new Actor(null, RULE, null);
    }

    public static Actor ai() {
        return new Actor(null, AI, null);
    }

    public static Actor system() {
        return new Actor(null, SYSTEM, null);
    }
}
