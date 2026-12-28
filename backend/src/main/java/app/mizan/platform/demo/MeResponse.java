package app.mizan.platform.demo;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Everything the SPA needs to render its shell for the signed-in user.
 *
 * @param user        the signed-in user
 * @param tenant      the workspace (a sandbox in the demo)
 * @param roles       role keys of the user's valid grants, sorted
 * @param permissions what the user may do, sorted (the server enforces the same list)
 * @param entities    the legal entities the session may see (the {@code X-Mizan-Entity} candidates), by code
 * @param personas    personas of the persona switcher
 */
public record MeResponse(UserInfo user, TenantInfo tenant, List<String> roles, List<String> permissions,
        List<EntityInfo> entities, List<PersonaView> personas, DemoAuthenticator demoAuthenticator) {

    public MeResponse(UserInfo user, TenantInfo tenant, List<String> roles, List<String> permissions,
            List<EntityInfo> entities, List<PersonaView> personas) {
        this(user, tenant, roles, permissions, entities, personas, null);
    }

    public MeResponse withDemoAuthenticator(DemoAuthenticator authenticator) {
        return new MeResponse(user, tenant, roles, permissions, entities, personas, authenticator);
    }

    /**
     * r2a 6.3 (demo mode only): the current code of the persona's fixed public demo authenticator, for step-up.
     */
    public record DemoAuthenticator(String persona, String code, int secondsRemaining) {
    }

    public MeResponse {
        roles = List.copyOf(roles);
        permissions = List.copyOf(permissions);
        entities = List.copyOf(entities);
        personas = List.copyOf(personas);
    }

    /**
     * @param persona persona key
     * @param app     {@code backoffice} or {@code portal}: which shell the SPA opens after login
     * @param locale  preferred locale, e.g. {@code en}
     */
    public record UserInfo(UUID id, String displayName, String title, String persona, String app, String locale) {
    }

    /**
     * @param kind            {@code SEED}, {@code SANDBOX} or {@code REAL}
     * @param asOfDate        the workspace's business date
     * @param primaryEntityId the default legal entity of requests without {@code X-Mizan-Entity}
     */
    public record TenantInfo(UUID id, String name, String kind, Instant createdAt, LocalDate asOfDate,
            UUID primaryEntityId) {
    }

    /**
     * A legal entity the session may work in.
     *
     * @param mode {@code FINANCE_OPS} or {@code BOOKS}
     */
    public record EntityInfo(UUID id, String code, String nameEn, String nameAr, String mode,
            String functionalCurrency, String timeZone) {
    }
}
