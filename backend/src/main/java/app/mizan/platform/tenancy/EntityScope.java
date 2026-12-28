package app.mizan.platform.tenancy;

import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;

/**
 * The legal entities the current execution may see, and the kind of principal it runs for.
 *
 * <p>Bound together with the tenant (a {@link ScopedValue}, like {@link TenantContext}): web requests bind the
 * session's entities ({@code ents} claim) as {@link PrincipalKind#STAFF}; jobs, seed builders and startup work bind
 * every entity of their tenant as {@link PrincipalKind#SYSTEM} through {@link #runWithAll}/{@link #callWithAll}. The
 * tenant-aware transaction manager copies the binding into {@code app.entity_ids} and {@code app.principal_kind} when a
 * transaction begins, where the RESTRICTIVE {@code entity_scope} policy of every entity-owned table reads it. Code that
 * binds only a tenant ({@link TenantContext#runAs}) gets the empty scope: entity-owned rows are invisible.
 *
 * <p>A {@link PrincipalKind#PORTAL portal} binding also carries the portal user's party and user id
 * ({@link #runAsPortal}), which the transaction manager writes to {@code app.party_id} and {@code app.user_id}: the
 * RESTRICTIVE {@code portal_fence} policy of portal-readable tables (V8 {@code platform_enable_portal_fence}) shows a
 * portal session only its own party's or user's rows, and nothing when neither is bound.
 *
 * <p>As with the tenant, bind before the transaction starts; re-binding inside a running transaction does not change
 * that transaction.
 */
public final class EntityScope {

    /**
     * What is bound: the tenant the scope belongs to, the principal kind, the visible entities and, for portal sessions
     * only, the portal user's party and user (each may be null).
     */
    record Binding(UUID tenantId, PrincipalKind kind, List<UUID> entityIds, UUID partyId, UUID userId) {
    }

    /**
     * The values the transaction manager writes at transaction begin, one per setting.
     *
     * @param entityIds     {@code app.entity_ids}: a Postgres uuid array literal, {@code {}} when nothing is bound
     * @param principalKind {@code app.principal_kind}: {@code staff}, {@code system}, {@code portal}, or {@code ""}
     * @param partyId       {@code app.party_id}: the portal user's party, {@code ""} unless a portal party is bound
     * @param userId        {@code app.user_id}: the portal user, {@code ""} unless a portal user is bound
     */
    public record TransactionSettings(String entityIds, String principalKind, String partyId, String userId) {
    }

    private static final ScopedValue<Binding> CURRENT = ScopedValue.newInstance();

    private static final long ALL_ENTITIES_TTL_NANOS = 60_000_000_000L;
    private static final int CACHE_SWEEP_THRESHOLD = 4096;

    private record CachedEntities(List<UUID> entityIds, long loadedAtNanos) {
    }

    /** Loaders of "all entities of a tenant"; the newest registered one is used (one per application context). */
    private static final List<Function<UUID, List<UUID>>> LOADERS = new CopyOnWriteArrayList<>();
    private static final ConcurrentMap<UUID, CachedEntities> ALL_ENTITIES = new ConcurrentHashMap<>();

    private EntityScope() {
    }

    /**
     * The entities visible to the current execution: the bound scope when it belongs to the bound tenant, otherwise
     * (nothing bound, or only a tenant) the empty list.
     */
    public static List<UUID> current() {
        return binding().map(Binding::entityIds).orElse(List.of());
    }

    /** The principal kind of the current execution, when a scope is bound for the bound tenant. */
    public static Optional<PrincipalKind> principalKind() {
        return binding().map(Binding::kind);
    }

    /** True when {@code entityId} is in the current scope. */
    public static boolean contains(UUID entityId) {
        return entityId != null && current().contains(entityId);
    }

    /** The party of the current portal session ({@code app.party_id}), when one is bound. */
    public static Optional<UUID> portalPartyId() {
        return binding().map(Binding::partyId);
    }

    /** The user of the current portal session ({@code app.user_id}), when one is bound. */
    public static Optional<UUID> portalUserId() {
        return binding().map(Binding::userId);
    }

    /**
     * Runs {@code work} with the tenant, principal kind and entity scope bound. A {@link PrincipalKind#PORTAL} binding
     * made here has neither party nor user, so portal-fenced tables show it nothing; portal sessions use
     * {@link #runAsPortal}.
     */
    public static void runAs(UUID tenantId, PrincipalKind kind, Collection<UUID> entityIds, Runnable work) {
        run(binding(tenantId, kind, entityIds, null, null), work);
    }

    /** Runs {@code work} with the tenant, principal kind and entity scope bound, and returns its result. */
    public static <T> T callAs(UUID tenantId, PrincipalKind kind, Collection<UUID> entityIds, Callable<T> work)
            throws Exception {
        return call(binding(tenantId, kind, entityIds, null, null), work);
    }

    /**
     * Runs {@code work} as a {@link PrincipalKind#PORTAL portal} session of {@code partyId} and/or {@code userId}
     * (either may be null, not both) with the tenant and entity scope bound (R2a portal sessions; tests).
     */
    public static void runAsPortal(UUID tenantId, Collection<UUID> entityIds, UUID partyId, UUID userId,
            Runnable work) {
        run(portalBinding(tenantId, entityIds, partyId, userId), work);
    }

    /** {@link #runAsPortal} with a result. */
    public static <T> T callAsPortal(UUID tenantId, Collection<UUID> entityIds, UUID partyId, UUID userId,
            Callable<T> work) throws Exception {
        return call(portalBinding(tenantId, entityIds, partyId, userId), work);
    }

    /** Runs {@code work} as {@link PrincipalKind#SYSTEM} with the tenant and all of its entities bound (jobs). */
    public static void runWithAll(UUID tenantId, Runnable work) {
        runAs(tenantId, PrincipalKind.SYSTEM, allOf(tenantId), work);
    }

    /** {@link #runWithAll} with a result. */
    public static <T> T callWithAll(UUID tenantId, Callable<T> work) throws Exception {
        return callAs(tenantId, PrincipalKind.SYSTEM, allOf(tenantId), work);
    }

    /**
     * Every legal entity of the tenant, sorted by code. Cached for a minute per tenant; call {@link #evictAll} after
     * creating or deleting an entity.
     *
     * @throws IllegalStateException when no application context has registered a loader (plain unit tests)
     */
    public static List<UUID> allOf(UUID tenantId) {
        Objects.requireNonNull(tenantId, "tenantId");
        long now = System.nanoTime();
        CachedEntities cached = ALL_ENTITIES.get(tenantId);
        if (cached != null && now - cached.loadedAtNanos() < ALL_ENTITIES_TTL_NANOS) {
            return cached.entityIds();
        }
        if (LOADERS.isEmpty()) {
            throw new IllegalStateException("No entity loader registered: EntityScope.allOf needs the application context");
        }
        List<UUID> loaded = List.copyOf(LOADERS.getLast().apply(tenantId));
        if (ALL_ENTITIES.size() >= CACHE_SWEEP_THRESHOLD) {
            ALL_ENTITIES.values().removeIf(entry -> now - entry.loadedAtNanos() >= ALL_ENTITIES_TTL_NANOS);
        }
        ALL_ENTITIES.put(tenantId, new CachedEntities(loaded, now));
        return loaded;
    }

    /** Forgets the cached entity list of a tenant (after an entity was created, or the tenant deleted). */
    public static void evictAll(UUID tenantId) {
        ALL_ENTITIES.remove(tenantId);
    }

    /**
     * Registers the loader behind {@link #allOf}. Platform wiring only: the loader must read the tenant's
     * {@code legal_entity} ids in a transaction of its own.
     */
    public static void registerLoader(Function<UUID, List<UUID>> loader) {
        LOADERS.add(Objects.requireNonNull(loader, "loader"));
    }

    /** Removes a loader registered with {@link #registerLoader} (when its application context closes). */
    public static void unregisterLoader(Function<UUID, List<UUID>> loader) {
        LOADERS.remove(loader);
        ALL_ENTITIES.clear();
    }

    /** The binding of the current execution, when it belongs to the bound tenant. */
    static Optional<Binding> binding() {
        if (!CURRENT.isBound()) {
            return Optional.empty();
        }
        Binding binding = CURRENT.get();
        Optional<UUID> tenant = TenantContext.current();
        return tenant.isPresent() && tenant.get().equals(binding.tenantId()) ? Optional.of(binding) : Optional.empty();
    }

    /**
     * The entity ids literal and the principal kind setting of {@link #transactionSettings()}, as the contracts phase
     * exposed them.
     *
     * @deprecated use {@link #transactionSettings()}, which also carries the portal party and user
     */
    @Deprecated(since = "R1 build")
    public static String[] settingsForTransaction() {
        TransactionSettings settings = transactionSettings();
        return new String[] {settings.entityIds(), settings.principalKind()};
    }

    /**
     * The values the transaction manager writes for the current execution ({@code app.entity_ids},
     * {@code app.principal_kind}, {@code app.party_id}, {@code app.user_id}). Without a scope binding for the bound
     * tenant: the empty scope and empty strings, so entity-owned and portal-fenced rows stay invisible.
     */
    public static TransactionSettings transactionSettings() {
        Optional<Binding> bound = binding();
        if (bound.isEmpty()) {
            return new TransactionSettings("{}", "", "", "");
        }
        Binding binding = bound.get();
        StringBuilder literal = new StringBuilder("{");
        List<UUID> ids = binding.entityIds();
        for (int i = 0; i < ids.size(); i++) {
            if (i > 0) {
                literal.append(',');
            }
            literal.append(ids.get(i));
        }
        return new TransactionSettings(literal.append('}').toString(), binding.kind().setting(),
                binding.partyId() == null ? "" : binding.partyId().toString(),
                binding.userId() == null ? "" : binding.userId().toString());
    }

    private static void run(Binding binding, Runnable work) {
        Objects.requireNonNull(work, "work");
        TenantContext.runAs(binding.tenantId(), () -> ScopedValue.where(CURRENT, binding).run(work));
    }

    private static <T> T call(Binding binding, Callable<T> work) throws Exception {
        Objects.requireNonNull(work, "work");
        return TenantContext.callAs(binding.tenantId(), () -> ScopedValue.where(CURRENT, binding).call(work::call));
    }

    private static Binding portalBinding(UUID tenantId, Collection<UUID> entityIds, UUID partyId, UUID userId) {
        if (partyId == null && userId == null) {
            throw new IllegalArgumentException("A portal session needs its party, its user or both");
        }
        return binding(tenantId, PrincipalKind.PORTAL, entityIds, partyId, userId);
    }

    private static Binding binding(UUID tenantId, PrincipalKind kind, Collection<UUID> entityIds, UUID partyId,
            UUID userId) {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(kind, "kind");
        List<UUID> ids = entityIds == null ? List.of() : entityIds.stream().filter(Objects::nonNull).distinct().toList();
        // only portal sessions carry a party or a user: the fence must not depend on what staff code happens to bind
        boolean portal = kind == PrincipalKind.PORTAL;
        return new Binding(tenantId, kind, ids, portal ? partyId : null, portal ? userId : null);
    }
}
