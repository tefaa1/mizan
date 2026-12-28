package app.mizan.platform.security;

/**
 * Marker of a bean that signs users in without a password: the demo's one-click persona logins and the services behind
 * them (ADR-015). Such beans are registered only in {@code app.auth.mode=demo}; in {@code prod} the startup fails while
 * any bean of this type is defined ({@code AuthModeGuard}), so a persona login cannot slip into a deployment through a
 * missing condition or a stray configuration class.
 */
public interface PersonaLogin {
}
