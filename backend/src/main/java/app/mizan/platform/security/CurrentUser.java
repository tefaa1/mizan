package app.mizan.platform.security;

import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * The signed-in back-office user of the current request, for domain services (makers, deciders, segregation of
 * duties). Every accessor except {@link #isAuthenticated()} throws
 * {@link org.springframework.security.authentication.AuthenticationCredentialsNotFoundException} (401) when the request
 * is anonymous or runs outside a request (jobs act as the system and pass their actor explicitly).
 */
public interface CurrentUser {

    boolean isAuthenticated();

    /** {@code app_user.id}. */
    UUID userId();

    /** {@code app_user.persona_key}, e.g. {@code finance_manager}. */
    String personaKey();

    /** True when the session holds the permission. */
    boolean has(Permission permission);

    /** The roles of the user's valid grants. */
    Set<Role> roles();

    /** The legal entities the session may see. */
    List<UUID> entityIds();
}
