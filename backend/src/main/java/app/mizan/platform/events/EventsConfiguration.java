package app.mizan.platform.events;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.binder.MeterBinder;
import java.time.Clock;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(EventProperties.class)
class EventsConfiguration {

    /** Real time comes from a {@link Clock} bean when one exists, else the system UTC clock. */
    @Bean
    EventHub eventHub(JsonMapper json, ObjectProvider<TopicSnapshotProvider> snapshotProviders,
            ObjectProvider<EventTopic> topics, PlatformTransactionManager transactionManager,
            EventProperties properties, ObjectProvider<Clock> clock) {
        TransactionTemplate readOnly = new TransactionTemplate(transactionManager);
        readOnly.setReadOnly(true);
        return new EventHub(json, () -> snapshotProviders.orderedStream().toList(),
                () -> topics.orderedStream().toList(), readOnly, properties, clock.getIfAvailable(Clock::systemUTC));
    }

    @Bean
    MeterBinder eventStreamMetrics(EventHub hub) {
        return registry -> Gauge.builder("mizan.events.subscriptions", hub, EventHub::subscriberCount)
                .description("Open Server-Sent Events streams")
                .register(registry);
    }
}
