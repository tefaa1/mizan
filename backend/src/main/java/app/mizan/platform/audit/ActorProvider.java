package app.mizan.platform.audit;

/**
 * Resolves the actor of the current execution, e.g. the signed-in user of a web request. The security layer provides
 * the real implementation; without one, {@link AuditConfiguration} falls back to {@link Actor#system()}.
 */
@FunctionalInterface
public interface ActorProvider {

    Actor currentActor();
}
