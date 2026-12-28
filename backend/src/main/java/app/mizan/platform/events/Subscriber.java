package app.mizan.platform.events;

import java.time.Instant;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Who opens a client stream, taken from the session of the request. The stream carries only declared topics these
 * permissions allow ({@link EventTopic}), and it ends when the session does: at {@code expiresAt}, or as soon as the
 * session is signed out, replaced or its sandbox deleted ({@link EventHub#closeUser}, {@link EventHub#closeTenant}).
 *
 * @param expiresAt when the session token expires; {@code null} when it has no expiry
 */
public record Subscriber(UUID tenantId, UUID userId, Set<String> permissions, Instant expiresAt) {

    public Subscriber {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(userId, "userId");
        permissions = permissions == null ? Set.of() : Set.copyOf(permissions);
    }
}
