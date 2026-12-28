package app.mizan.platform.demo;

import app.mizan.platform.audit.Actor;
import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.demo.DemoDirectory.DemoUser;
import app.mizan.platform.demo.DemoDirectory.TenantRecord;
import app.mizan.platform.events.EventHub;
import app.mizan.platform.security.ConditionalOnDemoMode;
import app.mizan.platform.security.PersonaLogin;
import app.mizan.platform.security.Role;
import app.mizan.platform.security.SessionTokens;
import app.mizan.platform.security.SessionUser;
import app.mizan.platform.security.SessionVersions;
import app.mizan.platform.security.TenantActivityTracker;
import app.mizan.platform.web.DomainException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * One-click demo sessions on top of sandbox tenants.
 *
 * <ul>
 *   <li><b>Login without a session:</b> claims a WARM sandbox from the pool ({@link SandboxPool}; rate limited per
 *       client) and signs in the persona's user there. Request threads never clone: when the pool is empty the login
 *       waits up to {@code app.demo.pool.claim-timeout}, then answers 503 {@code demo_warming_up} (and the rate-limit
 *       unit is given back).</li>
 *   <li><b>Login with a sandbox session:</b> a persona switch inside the same sandbox, so the visitor keeps their data.
 *       The previous persona's sessions are revoked: a copy of the old cookie (another tab, a stolen token) stops
 *       working, and its event streams end.</li>
 *   <li><b>Reset:</b> a fresh sandbox from the pool for the same persona; the old one is retired at once (its sessions
 *       end) and deleted by the pool worker on its next pass.</li>
 *   <li><b>Me and logout</b> are not demo features: {@link UserSessions} serves them in every auth mode.</li>
 * </ul>
 *
 * <p>Demo mode only ({@link ConditionalOnDemoMode}, ADR-015): in {@code app.auth.mode=prod} this bean does not exist.
 * It is a {@link PersonaLogin}, so a prod startup fails if it is ever defined there.
 *
 * <p>Every database step binds its tenant in {@code TenantContext} <em>before</em> its transaction starts, so the
 * tenant-aware transaction manager hands it to row-level security. Audit entries name the user who signs in.
 */
@Service
@ConditionalOnDemoMode
class DemoSessions implements PersonaLogin {

    private static final Logger log = LoggerFactory.getLogger(DemoSessions.class);

    /** A signed-in session: the token for the cookie and the body for the SPA. */
    record Login(Jwt token, MeResponse me) {
    }

    private final DemoDirectory directory;
    private final SandboxPool pool;
    private final SandboxRateLimiter rateLimiter;
    private final SessionTokens tokens;
    private final SessionIssuer issuer;
    private final SessionVersions versions;
    private final TenantActivityTracker activity;
    private final EventHub events;
    private final AuditLog audit;
    private final JdbcClient jdbc;
    private final UUID seedTenantId;
    private final TransactionTemplate writeTx;
    private final TransactionTemplate readTx;
    private final int maxLivePerClient;
    /** Per client key, its live sandboxes, oldest first (in memory, per instance, like the rate limit; fix SEC-8). */
    private final Map<String, Deque<UUID>> liveByClient = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Deque<UUID>> eldest) {
            return size() > 10_000;
        }
    };

    /** The seed never changes while the application runs (only migrations touch it), so it is read once. */
    private volatile List<PersonaView> seedPersonas;
    private volatile String seedName;

    DemoSessions(DemoDirectory directory, SandboxPool pool, SandboxRateLimiter rateLimiter,
            SessionTokens tokens, SessionVersions versions, TenantActivityTracker activity, EventHub events,
            AuditLog audit, JdbcClient jdbc, DemoProperties properties, PlatformTransactionManager transactions,
            SessionIssuer issuer) {
        this.issuer = issuer;
        this.directory = directory;
        this.pool = pool;
        this.activity = activity;
        this.jdbc = jdbc;
        this.rateLimiter = rateLimiter;
        this.tokens = tokens;
        this.versions = versions;
        this.events = events;
        this.audit = audit;
        this.seedTenantId = properties.seedTenantId();
        this.maxLivePerClient = Math.max(1, properties.sandbox().maxLivePerClient());
        this.writeTx = new TransactionTemplate(transactions);
        this.readTx = new TransactionTemplate(transactions);
        this.readTx.setReadOnly(true);
    }

    /** The personas of the seed company, as shown on the login page and in the persona switcher. */
    List<PersonaView> personas() {
        List<PersonaView> personas = seedPersonas;
        if (personas == null) {
            personas = inTenant(seedTenantId, () -> readTx.execute(status -> directory.personas(seedTenantId)));
            if (!personas.isEmpty()) {
                seedPersonas = personas;
            }
        }
        return personas;
    }

    /**
     * Signs in as {@code persona}: a persona switch when {@code current} is a valid session of a live sandbox, otherwise
     * a new sandbox (which takes a token from the caller's rate limit).
     *
     * @param client the caller's rate-limit key ({@link ClientAddresses#rateLimitKey})
     */
    Login login(String persona, Optional<SessionUser> current, String client) {
        return login(persona, current, client, null);
    }

    /** r2b 6.6: {@code scenario} picks the SEED tenant a new sandbox is cloned from. */
    Login login(String persona, Optional<SessionUser> current, String client, String scenario) {
        List<PersonaView> personas = personas();
        requireKnownPersona(persona, personas);
        // a revoked session (signed out, replaced by a persona switch) is no ticket into its sandbox
        Optional<SessionUser> sandboxSession = current
                .filter(session -> isLiveSandbox(session.tenantId()) && versions.isCurrent(session));
        if (sandboxSession.isPresent()) {
            return switchPersona(sandboxSession.get(), persona, personas);
        }
        rateLimiter.acquire(client);
        return claimSandbox(persona, personas, client, scenario, (user, sandboxId) -> audit.record(Actor.human(user.id()),
                "auth.login", "app_user", user.id().toString(),
                user.displayName() + " (" + user.title() + ") signed in to a new demo sandbox",
                Map.of("persona", persona)));
    }

    /**
     * Replaces the caller's sandbox with a fresh one from the pool, signed in as the same persona. The old sandbox is
     * retired first thing after the new session exists (its sessions end at once); the pool worker deletes it. When the
     * pool has nothing ready, the caller keeps the old sandbox and gets 503 {@code demo_warming_up}.
     */
    Login reset(SessionUser current, String client) {
        return reset(current, client, null);
    }

    Login reset(SessionUser current, String client, String scenario) {
        UUID previousSandbox = current.tenantId();
        TenantRecord tenant = directory.tenant(previousSandbox).orElseThrow(DemoSessions::sessionGone);
        if (!tenant.isSandbox()) {
            throw DomainException.conflict("not_a_sandbox", "Only a demo sandbox can be reset.");
        }
        if (tenant.isRetired()) {
            throw sessionGone();
        }
        rateLimiter.acquire(client);
        String seed = seedName();
        Login login = claimSandbox(current.persona(), personas(), client, scenario, (user, sandboxId) -> audit.record(
                Actor.human(user.id()), "demo.reset", "tenant", sandboxId.toString(),
                "Reset the demo: a fresh sandbox of " + seed + " replaced the previous one",
                Map.of("persona", current.persona(), "previousSandboxId", previousSandbox.toString())));
        retire(previousSandbox);
        // fix SEC-4: not deleted here. A request still in flight in another tab of the old sandbox (or its event stream)
        // would race a delete under its feet, and every reset would run a whole-tenant delete on a request thread. The
        // pool worker deletes RETIRED sandboxes on its next pass (SandboxPool.pass), off the request path.
        log.info("Demo reset: sandbox {} replaced by {}", previousSandbox, login.me().tenant().id());
        return login;
    }

    // --- steps ------------------------------------------------------------------------------------------------------

    @FunctionalInterface
    private interface AuditStep {
        void record(DemoUser user, UUID sandboxId);
    }

    /**
     * Claims a warm sandbox and signs the persona in there. A 503 from the pool gives the rate-limit unit back: the
     * visitor got nothing and is told to retry.
     */
    private Login claimSandbox(String persona, List<PersonaView> personas, String client, String scenario,
            AuditStep auditStep) {
        UUID sandboxId;
        try {
            sandboxId = scenario == null || SandboxPool.DEFAULT_SCENARIO.equals(scenario) ? pool.claim(persona)
                    : pool.claimScenario(persona, scenario);
        } catch (DomainException e) {
            rateLimiter.release(client);
            throw e;
        }
        Login login = inTenant(sandboxId, () -> writeTx.execute(status -> {
            DemoUser user = directory.activeUser(sandboxId, persona)
                    .orElseThrow(() -> unknownPersona(personas));
            Login result = issue(sandboxId, user, personas);
            auditStep.record(user, sandboxId);
            return result;
        }));
        // the client key shows whether visitors are told apart (many sandboxes under one key: a proxy hides them)
        log.info("Sandbox {} claimed for persona {} (client {})", sandboxId, persona, client);
        retireBeyondClientCap(client, sandboxId);
        return login;
    }

    /**
     * Fix SEC-8: one client keeps at most {@code app.demo.sandbox.max-live-per-client} live sandboxes. Claiming one more
     * retires the client's oldest (the pool worker deletes it), so a single visitor cannot fill the sandbox cap and push
     * other visitors' sandboxes out of it. Sandboxes already retired or deleted no longer count.
     */
    private void retireBeyondClientCap(String client, UUID claimed) {
        List<UUID> surplus = new ArrayList<>();
        synchronized (liveByClient) {
            Deque<UUID> live = liveByClient.computeIfAbsent(client, key -> new ArrayDeque<>());
            live.removeIf(id -> !isLiveSandboxInItsTenant(id));
            live.addLast(claimed);
            while (live.size() > maxLivePerClient) {
                surplus.add(live.pollFirst());
            }
        }
        for (UUID sandboxId : surplus) {
            retire(sandboxId);
            log.info("Sandbox {} retired: client {} holds more than {} live sandboxes", sandboxId, client,
                    maxLivePerClient);
        }
    }

    private boolean isLiveSandboxInItsTenant(UUID sandboxId) {
        return inTenant(sandboxId, () -> readTx.execute(status -> isLiveSandbox(sandboxId)));
    }

    /**
     * Marks a sandbox RETIRED ({@code platform_retire_sandbox}, which only accepts the tenant bound to the
     * transaction): the security filter treats it as gone from the next request on, and its event streams end now.
     */
    private void retire(UUID sandboxId) {
        inTenant(sandboxId, () -> writeTx.execute(status -> jdbc.sql("select platform_retire_sandbox(:id)")
                .param("id", sandboxId)
                .query(Boolean.class)
                .single()));
        activity.forget(sandboxId);
        events.closeTenant(sandboxId);
    }

    private Login switchPersona(SessionUser current, String persona, List<PersonaView> personas) {
        UUID sandboxId = current.tenantId();
        return inTenant(sandboxId, () -> writeTx.execute(status -> {
            DemoUser user = directory.activeUser(sandboxId, persona).orElseThrow(() -> unknownPersona(personas));
            if (!user.id().equals(current.userId())) {
                // the previous persona's token must not stay usable next to the new one
                versions.revoke(current.userId());
                events.closeUser(sandboxId, current.userId());
            }
            Login login = issue(sandboxId, user, personas);
            if (!persona.equals(current.persona())) {
                String from = directory.user(sandboxId, current.userId())
                        .map(DemoUser::displayName)
                        .orElse(current.persona());
                audit.record(Actor.human(user.id()), "auth.persona_switch", "app_user", user.id().toString(),
                        "Switched persona from " + from + " to " + user.displayName(),
                        Map.of("fromPersona", current.persona(), "toPersona", persona));
            }
            return login;
        }));
    }

    /**
     * Issues the session token for a user of {@code tenantId}. Runs inside that tenant's transaction. Roles are those
     * of the user's ACTIVE grants valid on the tenant's business date; permissions are their union; the entity scope
     * ({@code ents}) is the union of the grants' entities, or every entity of the tenant when a grant covers all.
     */
    private Login issue(UUID tenantId, DemoUser user, List<PersonaView> personas) {
        SessionIssuer.Issued issued = issuer.issue(tenantId, user, personas, null);
        return new Login(issued.token(), issued.me());
    }

    /**
     * Fix SEC-1: per entity of the scope, the permissions of the grants that cover it (a grant without an entity list
     * covers every entity). A role granted on one entity gives nothing on another; the session's permissions are those
     * of the request's entity ({@code SessionUser.of}).
     */
    private static Map<UUID, List<String>> entityPermissions(List<DemoDirectory.Grant> grants, List<UUID> scope) {
        Map<UUID, List<String>> perEntity = new LinkedHashMap<>();
        for (UUID entity : scope) {
            List<Role> covering = grants.stream()
                    .filter(grant -> grant.entityIds() == null || grant.entityIds().contains(entity))
                    .map(grant -> Role.fromKey(grant.role()))
                    .flatMap(Optional::stream)
                    .distinct()
                    .toList();
            perEntity.put(entity, List.copyOf(Role.permissionsOf(covering)));
        }
        return perEntity;
    }

    /** The entities of the grants, in code order; every entity when a grant has no entity list. */
    private static List<UUID> entityScope(List<DemoDirectory.Grant> grants, List<MeResponse.EntityInfo> entities) {
        if (grants.stream().anyMatch(grant -> grant.entityIds() == null)) {
            return entities.stream().map(MeResponse.EntityInfo::id).toList();
        }
        Set<UUID> granted = new HashSet<>();
        grants.forEach(grant -> granted.addAll(grant.entityIds()));
        return entities.stream().map(MeResponse.EntityInfo::id).filter(granted::contains).toList();
    }

    private boolean isLiveSandbox(UUID tenantId) {
        return directory.tenant(tenantId).map(tenant -> tenant.isSandbox() && !tenant.isRetired()).orElse(false);
    }

    private String seedName() {
        String name = seedName;
        if (name == null) {
            name = directory.tenant(seedTenantId)
                    .map(TenantRecord::name)
                    .orElseThrow(() -> new IllegalStateException("Seed tenant " + seedTenantId + " is missing"));
            seedName = name;
        }
        return name;
    }

    private static void requireKnownPersona(String persona, List<PersonaView> personas) {
        PersonaView view = personas.stream()
                .filter(p -> p.key().equals(persona))
                .findFirst()
                .orElseThrow(() -> unknownPersona(personas));
        if (!view.available()) {
            throw DomainException.badRequest("persona_unavailable",
                    view.displayName() + " uses the portal, which opens in a later release. Pick a back-office persona.");
        }
    }

    private static DomainException unknownPersona(List<PersonaView> personas) {
        String known = personas.stream()
                .filter(PersonaView::available)
                .map(PersonaView::key)
                .collect(Collectors.joining(", "));
        return DomainException.badRequest("unknown_persona", "Unknown persona. Pick one of: " + known + ".");
    }

    private static DomainException sessionGone() {
        return UserSessions.sessionGone();
    }

    private static <T> T inTenant(UUID tenantId, Supplier<T> work) {
        return UserSessions.inTenant(tenantId, work);
    }
}
