package app.mizan.platform.tenancy;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

import app.mizan.TestcontainersConfiguration;
import app.mizan.platform.ids.Ids;
import jakarta.servlet.http.Cookie;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.stream.Stream;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Test fixtures: tenants, users, calendars and legal entities created as the owner (bypassing RLS), sessions, and
 * tenant- and entity-bound transactions.
 */
public final class TestTenants {

    /** The seed company of V2/V5. */
    public static final UUID SEED_TENANT = UUID.fromString("00000000-0000-0000-0000-000000000001");

    /** The seed's entity EG01 and its calendar EG. */
    public static final UUID SEED_ENTITY = UUID.fromString("00000000-0000-0000-0004-000000000001");
    public static final UUID SEED_CALENDAR = UUID.fromString("00000000-0000-0000-0001-000000000001");

    /** The business date new test tenants start on (the seed's, a Wednesday). */
    public static final LocalDate AS_OF_DATE = LocalDate.of(2026, 12, 2);

    private TestTenants() {
    }

    /** JDBC as the migration owner (a superuser): sees and writes every tenant. */
    public static JdbcClient owner() {
        return TestcontainersConfiguration.ownerJdbc();
    }

    public static UUID createTenant(String kind) {
        return createTenant("Test tenant " + kind.toLowerCase(), kind, "{}");
    }

    public static UUID createTenant(String name, String kind, String settingsJson) {
        UUID id = Ids.newId();
        owner().sql("""
                        insert into tenant (id, name, kind, as_of_date, settings)
                        values (:id, :name, :kind, :asOf, cast(:settings as jsonb))
                        """)
                .param("id", id)
                .param("name", name)
                .param("kind", kind)
                .param("asOf", AS_OF_DATE)
                .param("settings", settingsJson)
                .update();
        return id;
    }

    public static UUID createUser(UUID tenantId, String personaKey, String displayName) {
        UUID id = Ids.newId();
        owner().sql("""
                        insert into app_user (id, tenant_id, persona_key, display_name, title, email, app)
                        values (:id, :tenantId, :persona, :name, 'Tester', :email, 'backoffice')
                        """)
                .param("id", id)
                .param("tenantId", tenantId)
                .param("persona", personaKey)
                .param("name", displayName)
                .param("email", personaKey + "@test.example")
                .update();
        return id;
    }

    /** A business calendar of the tenant: weekend Friday and Saturday, no holidays. */
    public static UUID createCalendar(UUID tenantId, String code) {
        UUID id = Ids.newId();
        owner().sql("""
                        insert into business_calendar (id, tenant_id, code, name_en, name_ar)
                        values (:id, :tenantId, :code, :code, :code)
                        """)
                .param("id", id)
                .param("tenantId", tenantId)
                .param("code", code)
                .update();
        return id;
    }

    /**
     * A FINANCE_OPS legal entity (EGP, Africa/Cairo) of the tenant with a calendar of its own. The first entity of a
     * tenant becomes its primary entity.
     */
    public static UUID createEntity(UUID tenantId, String code) {
        UUID calendarId = createCalendar(tenantId, "CAL-" + code);
        UUID id = Ids.newId();
        owner().sql("""
                        insert into legal_entity (id, tenant_id, code, name_en, name_ar, country_pack, mode,
                                                  functional_currency, time_zone, calendar_id)
                        values (:id, :tenantId, :code, :code, :code, 'EG', 'FINANCE_OPS', 'EGP', 'Africa/Cairo',
                                :calendarId)
                        """)
                .param("id", id)
                .param("tenantId", tenantId)
                .param("code", code)
                .param("calendarId", calendarId)
                .update();
        owner().sql("update tenant set primary_entity_id = :entityId where id = :tenantId and primary_entity_id is null")
                .param("entityId", id)
                .param("tenantId", tenantId)
                .update();
        EntityScope.evictAll(tenantId);
        return id;
    }

    /**
     * An authenticated session of {@code userId} in {@code tenantId} with the given permissions and no legal entity,
     * in the shape of the session token's claims ({@code sub}, {@code tid}, {@code persona}, {@code roles},
     * {@code perms}, {@code ents}). The tenant row must exist (the security filter answers 401 for a session of a
     * deleted tenant); state-changing requests also need {@link #xsrf()}.
     */
    public static RequestPostProcessor session(UUID tenantId, UUID userId, String... permissions) {
        return session(tenantId, userId, List.of(), permissions);
    }

    /** {@link #session(UUID, UUID, String...)} whose entity scope ({@code ents}) is {@code entityIds}. */
    public static RequestPostProcessor session(UUID tenantId, UUID userId, Collection<UUID> entityIds,
            String... permissions) {
        return jwt()
                .jwt(token -> token
                        .subject(userId.toString())
                        .audience(List.of("backoffice"))
                        .claim("tid", tenantId.toString())
                        .claim("persona", "tester")
                        .claim("roles", List.of())
                        .claim("perms", List.of(permissions))
                        .claim("ents", entityIds.stream().map(UUID::toString).toList()))
                .authorities(Arrays.stream(permissions).<GrantedAuthority>map(SimpleGrantedAuthority::new).toList());
    }

    /**
     * The double-submit CSRF pair the SPA sends with every state-changing request: the {@code XSRF-TOKEN} cookie and
     * the same value in the {@code X-XSRF-TOKEN} header, checked by the application's real cookie-based CSRF setup.
     *
     * <p>Use this instead of spring-security-test's {@code csrf()}: that post-processor permanently replaces the CSRF
     * token repository of the (cached, shared) application context with a session-based one, which breaks the
     * cookie-based CSRF of every test that runs later in the same context.
     */
    public static RequestPostProcessor xsrf() {
        String token = UUID.randomUUID().toString();
        return request -> {
            Cookie[] existing = request.getCookies() == null ? new Cookie[0] : request.getCookies();
            request.setCookies(Stream.concat(Arrays.stream(existing), Stream.of(new Cookie("XSRF-TOKEN", token)))
                    .toArray(Cookie[]::new));
            request.addHeader("X-XSRF-TOKEN", token);
            return request;
        };
    }

    /**
     * Runs {@code work} in a new transaction with only {@code tenantId} bound: tenant-scoped rows are visible,
     * entity-owned rows are not (no entity scope, no principal kind).
     */
    public static <T> T inTenant(TransactionTemplate transactions, UUID tenantId, TransactionCallback<T> work) {
        return call(() -> TenantContext.callAs(tenantId, () -> transactions.execute(work)));
    }

    /** Runs {@code work} in a new transaction bound to the tenant, a principal kind and an entity scope. */
    public static <T> T inScope(TransactionTemplate transactions, UUID tenantId, PrincipalKind kind,
            Collection<UUID> entityIds, TransactionCallback<T> work) {
        return call(() -> EntityScope.callAs(tenantId, kind, entityIds, () -> transactions.execute(work)));
    }

    /**
     * Runs {@code work} in a new transaction as a {@code portal} session of {@code partyId} and/or {@code userId}
     * ({@code app.party_id}, {@code app.user_id}) with the tenant and entity scope bound: portal-fenced tables show only
     * the party's or the user's rows.
     */
    public static <T> T inPortal(TransactionTemplate transactions, UUID tenantId, Collection<UUID> entityIds,
            UUID partyId, UUID userId, TransactionCallback<T> work) {
        return call(() -> EntityScope.callAsPortal(tenantId, entityIds, partyId, userId,
                () -> transactions.execute(work)));
    }

    /** Runs {@code work} in a new transaction as the {@code system} principal with all of the tenant's entities. */
    public static <T> T asSystem(TransactionTemplate transactions, UUID tenantId, TransactionCallback<T> work) {
        return call(() -> EntityScope.callWithAll(tenantId, () -> transactions.execute(work)));
    }

    /** Runs {@code work} in a new transaction with no tenant bound. */
    public static <T> T withoutTenant(TransactionTemplate transactions, TransactionCallback<T> work) {
        return transactions.execute(work);
    }

    /** The SQLSTATE of the first {@link java.sql.SQLException} in the cause chain of {@code failure}, else null. */
    public static String sqlState(Throwable failure) {
        for (Throwable t = failure; t != null; t = t.getCause()) {
            if (t instanceof java.sql.SQLException sql && sql.getSQLState() != null) {
                return sql.getSQLState();
            }
        }
        return null;
    }

    private static <T> T call(Callable<T> callable) {
        try {
            return callable.call();
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
