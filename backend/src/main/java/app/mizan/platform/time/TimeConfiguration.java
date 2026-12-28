package app.mizan.platform.time;

import app.mizan.platform.calendar.BusinessCalendar;
import app.mizan.platform.events.EventTopic;
import app.mizan.platform.events.TopicSnapshotProvider;
import java.time.Clock;
import java.time.ZoneId;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ClockProperties.class)
class TimeConfiguration {

    /** Real time comes from a {@link Clock} bean when one exists (tests), else the system UTC clock. */
    @Bean
    TenantAppClock appClock(JdbcClient jdbc, PlatformTransactionManager transactionManager, BusinessCalendar calendar,
            ObjectProvider<Clock> clock, ClockProperties properties) {
        return new TenantAppClock(jdbc, transactionManager, calendar, clock.getIfAvailable(Clock::systemUTC),
                properties.cacheTtl(), ZoneId.of(properties.defaultZone()));
    }

    /** Every signed-in user sees the workspace's business date (the header clock), so the topic needs no permission. */
    @Bean
    EventTopic clockTopic() {
        return EventTopic.open(ClockAdvanceService.TOPIC);
    }

    /** New {@code clock} subscribers immediately learn the current business date. */
    @Bean
    TopicSnapshotProvider clockSnapshotProvider(TenantAppClock clock) {
        return new TopicSnapshotProvider() {
            @Override
            public String topic() {
                return ClockAdvanceService.TOPIC;
            }

            @Override
            public Object snapshot() {
                return clock.view();
            }
        };
    }
}
