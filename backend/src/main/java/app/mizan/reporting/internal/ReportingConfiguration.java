package app.mizan.reporting.internal;

import app.mizan.platform.events.EventTopic;
import app.mizan.reporting.ReportingTopics;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Declares the SSE topic {@code cockpit} (SPEC 2.9). */
@Configuration(proxyBeanMethods = false)
class ReportingConfiguration {

    @Bean
    EventTopic cockpitTopic() {
        return EventTopic.requiring(ReportingTopics.COCKPIT, ReportingTopics.REQUIRED_PERMISSION);
    }
}
