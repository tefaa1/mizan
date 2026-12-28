package app.mizan.platform.security;

import app.mizan.platform.audit.Actor;
import app.mizan.platform.audit.ActorProvider;
import org.springframework.stereotype.Component;

/**
 * The actor of a web request is its signed-in user ({@code HUMAN}, with the roles of the session as
 * {@code actor_role}); anything without a session (jobs, schedulers, public endpoints) is the platform itself
 * ({@code SYSTEM}). Rules and AI pass their actor explicitly to the audit log. Replaces the platform's
 * {@code @Fallback} provider.
 */
@Component
class SessionActorProvider implements ActorProvider {

    @Override
    public Actor currentActor() {
        return SessionUser.current()
                .map(user -> Actor.human(user.userId(), user.roles().isEmpty() ? null : String.join(",", user.roles())))
                .orElseGet(Actor::system);
    }
}
