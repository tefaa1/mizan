package app.mizan.platform.calendar;

import app.mizan.platform.tenancy.TenantContext;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.function.Supplier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * {@link BusinessCalendar} over {@code business_calendar} and {@code legal_entity}. Calendars and entity-to-calendar
 * links are cached per tenant for a minute; reads join the caller's transaction or open a read-only one (with the
 * bound tenant, so row-level security applies).
 */
@Component
class JdbcBusinessCalendar implements BusinessCalendar {

    private static final long TTL_NANOS = 60_000_000_000L;
    private static final int CACHE_SWEEP_THRESHOLD = 4096;

    private record Key(UUID tenantId, UUID id) {
    }

    private record Cached<T>(T value, long loadedAtNanos) {
    }

    private final JdbcClient jdbc;
    private final TransactionTemplate readOnly;
    private final ConcurrentMap<Key, Cached<CalendarRules>> calendars = new ConcurrentHashMap<>();
    private final ConcurrentMap<Key, Cached<UUID>> entityCalendars = new ConcurrentHashMap<>();

    JdbcBusinessCalendar(JdbcClient jdbc, PlatformTransactionManager transactionManager) {
        this.jdbc = jdbc;
        this.readOnly = new TransactionTemplate(transactionManager);
        this.readOnly.setReadOnly(true);
    }

    @Override
    public CalendarRules forEntity(UUID entityId) {
        Key key = new Key(TenantContext.require(), entityId);
        UUID calendarId = cached(entityCalendars, key, () -> readOnly.execute(status -> jdbc
                .sql("select calendar_id from legal_entity where id = :id")
                .param("id", entityId)
                .query(UUID.class)
                .optional()
                .orElseThrow(() -> new IllegalArgumentException("Legal entity " + entityId + " does not exist"))));
        return forCalendar(calendarId);
    }

    @Override
    public CalendarRules forCalendar(UUID calendarId) {
        Key key = new Key(TenantContext.require(), calendarId);
        return cached(calendars, key, () -> readOnly.execute(status -> jdbc
                .sql("""
                        select id, code, weekend_days::int[] as weekend_days, holiday_dates::text[] as holiday_dates
                        from business_calendar where id = :id
                        """)
                .param("id", calendarId)
                .query((rs, row) -> CalendarRules.of(
                        rs.getObject("id", UUID.class),
                        rs.getString("code"),
                        Arrays.asList((Integer[]) rs.getArray("weekend_days").getArray()),
                        Arrays.stream((String[]) rs.getArray("holiday_dates").getArray()).map(LocalDate::parse).toList()))
                .optional()
                .orElseThrow(() -> new IllegalArgumentException("Business calendar " + calendarId + " does not exist"))));
    }

    @Override
    public void evictCache() {
        evictAll();
    }

    /** Forgets every cached calendar, e.g. after holidays were edited. */
    void evictAll() {
        calendars.clear();
        entityCalendars.clear();
    }

    private static <T> T cached(ConcurrentMap<Key, Cached<T>> cache, Key key, Supplier<T> loader) {
        long now = System.nanoTime();
        Cached<T> entry = cache.get(key);
        if (entry != null && now - entry.loadedAtNanos() < TTL_NANOS) {
            return entry.value();
        }
        T value = loader.get();
        if (cache.size() >= CACHE_SWEEP_THRESHOLD) {
            cache.values().removeIf(e -> now - e.loadedAtNanos() >= TTL_NANOS);
        }
        cache.put(key, new Cached<>(value, now));
        return value;
    }
}
