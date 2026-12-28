package app.mizan.platform.events;

import java.util.Objects;
import java.util.Set;

/**
 * Declares a topic that browsers may subscribe to ({@code GET /api/events?topics=...}). Modules declare their topics
 * as beans, next to the code that publishes them, together with the permission a subscriber needs. A client can only
 * subscribe to declared topics that its session's permissions allow; anything else is refused before the stream opens.
 * (Server-side subscriptions through {@link EventHub#subscribe(java.util.UUID, java.util.Collection, EventSink)} are
 * not restricted.)
 *
 * @param name               the topic, e.g. {@code orders}
 * @param requiredPermission the permission a subscriber needs, or {@code null} when every signed-in user of the tenant
 *                           may subscribe
 */
public record EventTopic(String name, String requiredPermission) {

    public EventTopic {
        Objects.requireNonNull(name, "name");
    }

    /** A topic every signed-in user of the tenant may follow, e.g. the workspace clock. */
    public static EventTopic open(String name) {
        return new EventTopic(name, null);
    }

    /** A topic only users with {@code permission} may follow. */
    public static EventTopic requiring(String name, String permission) {
        return new EventTopic(name, Objects.requireNonNull(permission, "permission"));
    }

    boolean permits(Set<String> permissions) {
        return requiredPermission == null || permissions.contains(requiredPermission);
    }
}
