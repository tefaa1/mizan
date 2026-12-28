package app.mizan.reporting.internal;

import app.mizan.platform.jobs.JobQueue;
import app.mizan.platform.tenancy.TenantContext;
import app.mizan.platform.time.AppClock;
import app.mizan.reporting.SendDailyFlash;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Each minute, queues {@code reporting.send-daily-flash} for the subscribed entities (platform function
 * {@code platform_daily_flash_subscriptions()}) whose local time is past 08:00, once per business date
 * ({@code enqueueOnce} key {@code flash:{entityId}:{businessDate}}; the handler is idempotent on the outbox). Off with
 * the job runner ({@code app.jobs.enabled=false}).
 */
@Component
@ConditionalOnBooleanProperty(name = "app.jobs.enabled", matchIfMissing = true)
class DailyFlashScheduler {

    private static final Logger log = LoggerFactory.getLogger(DailyFlashScheduler.class);
    static final LocalTime SEND_AFTER = LocalTime.of(8, 0);

    record Subscription(UUID tenantId, UUID entityId, String timeZone) {
    }

    private final JdbcClient jdbc;
    private final JobQueue jobs;
    private final AppClock clock;
    private final TransactionTemplate transaction;
    private final Set<String> queued = ConcurrentHashMap.newKeySet();

    DailyFlashScheduler(JdbcClient jdbc, JobQueue jobs, AppClock clock, PlatformTransactionManager transactions) {
        this.jdbc = jdbc;
        this.jobs = jobs;
        this.clock = clock;
        this.transaction = new TransactionTemplate(transactions);
    }

    @Scheduled(initialDelayString = "${app.reporting.daily-flash-initial-delay:2m}",
            fixedDelayString = "${app.reporting.daily-flash-interval:1m}")
    void tick() {
        try {
            List<Subscription> subscriptions = transaction.execute(status -> jdbc.sql(
                            "select tenant_id, entity_id, time_zone from platform_daily_flash_subscriptions()")
                    .query((rs, n) -> new Subscription(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                            rs.getString(3)))
                    .list());
            for (Subscription s : subscriptions == null ? List.<Subscription>of() : subscriptions) {
                if (ZonedDateTime.now(Clock.system(ZoneId.of(s.timeZone()))).toLocalTime().isBefore(SEND_AFTER)) {
                    continue;
                }
                TenantContext.runAs(s.tenantId(), () -> transaction.executeWithoutResult(status -> {
                    LocalDate today = clock.today();
                    String key = "flash:" + s.entityId() + ":" + today;
                    if (queued.add(key)) {
                        jobs.enqueueOnce(DailyFlashes.JOB_TYPE, key, new SendDailyFlash(s.entityId(), today));
                    }
                }));
            }
        } catch (RuntimeException e) {
            log.warn("Could not queue the daily flashes; retried on the next tick", e);
        }
    }
}
