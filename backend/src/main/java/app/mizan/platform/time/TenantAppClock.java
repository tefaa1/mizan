package app.mizan.platform.time;

import app.mizan.platform.calendar.BusinessCalendar;
import app.mizan.platform.tenancy.TenantContext;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * {@link AppClock} on {@code tenant.as_of_date} and the time zone of the tenant's primary entity. A tenant's clock is
 * cached for {@code cacheTtl} (2 s by default) and evicted on every advance, so other instances see a change within the
 * TTL at worst.
 */
class TenantAppClock implements AppClock {

    /** What is cached per tenant. */
    record TenantClock(LocalDate asOfDate, UUID primaryEntityId, ZoneId zone, UUID calendarId) {
    }

    private record Cached(TenantClock clock, long loadedAtNanos) {
    }

    private static final int CACHE_SWEEP_THRESHOLD = 4096;

    private final JdbcClient jdbc;
    private final TransactionTemplate readOnly;
    private final BusinessCalendar calendar;
    private final Clock realClock;
    private final long ttlNanos;
    private final ZoneId defaultZone;
    private final ConcurrentMap<UUID, Cached> cache = new ConcurrentHashMap<>();

    TenantAppClock(JdbcClient jdbc, PlatformTransactionManager transactionManager, BusinessCalendar calendar,
            Clock realClock, Duration cacheTtl, ZoneId defaultZone) {
        this.jdbc = jdbc;
        this.readOnly = new TransactionTemplate(transactionManager);
        this.readOnly.setReadOnly(true);
        this.calendar = calendar;
        this.realClock = realClock;
        this.ttlNanos = cacheTtl.toNanos();
        this.defaultZone = defaultZone;
    }

    @Override
    public LocalDate today() {
        UUID tenantId = TenantContext.require();
        return SeedClock.current().orElseGet(() -> state(tenantId).asOfDate());
    }

    @Override
    public Instant instant() {
        return realClock.instant();
    }

    @Override
    public ZoneId zone() {
        return TenantContext.current().map(tenant -> state(tenant).zone()).orElse(defaultZone);
    }

    /** The clock of the bound tenant as the API reports it. */
    ClockView view() {
        TenantClock state = state(TenantContext.require());
        LocalDate next = state.calendarId() == null
                ? state.asOfDate().plusDays(1)
                : calendar.forCalendar(state.calendarId()).nextBusinessDay(state.asOfDate());
        return new ClockView(state.asOfDate(), state.zone().getId(), next);
    }

    /** Forgets the tenant's cached clock now and again after the current transaction completes. */
    void evict(UUID tenantId) {
        cache.remove(tenantId);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    cache.remove(tenantId);
                }
            });
        }
    }

    TenantClock state(UUID tenantId) {
        long now = System.nanoTime();
        Cached cached = cache.get(tenantId);
        if (cached != null && now - cached.loadedAtNanos() < ttlNanos) {
            return cached.clock();
        }
        TenantClock loaded = load(tenantId);
        if (cache.size() >= CACHE_SWEEP_THRESHOLD) {
            cache.values().removeIf(entry -> now - entry.loadedAtNanos() >= ttlNanos);
        }
        cache.put(tenantId, new Cached(loaded, now));
        return loaded;
    }

    /** Reads with the (already bound) tenant: {@code legal_entity} is tenant-scoped (RLS), {@code tenant} is not. */
    private TenantClock load(UUID tenantId) {
        return readOnly.execute(status -> jdbc.sql("""
                        select t.as_of_date, t.primary_entity_id, e.time_zone, e.calendar_id
                        from tenant t
                        left join legal_entity e on e.id = t.primary_entity_id
                        where t.id = :tenantId
                        """)
                .param("tenantId", tenantId)
                .query((rs, row) -> {
                    String zone = rs.getString("time_zone");
                    return new TenantClock(
                            rs.getObject("as_of_date", LocalDate.class),
                            rs.getObject("primary_entity_id", UUID.class),
                            zone == null ? defaultZone : ZoneId.of(zone),
                            rs.getObject("calendar_id", UUID.class));
                })
                .optional()
                .orElseThrow(() -> new IllegalStateException("Tenant " + tenantId + " does not exist")));
    }
}
