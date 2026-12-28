package app.mizan.intake.web;

import app.mizan.platform.events.EventTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Declares intake's SSE topic {@code ingestion} (file pipeline progress, {@code intake:read}). */
@Configuration(proxyBeanMethods = false)
class IntakeWebConfiguration {

    @Bean
    EventTopic ingestionTopic() {
        return EventTopic.requiring(IngestionProgress.TOPIC, IntakePermissions.INTAKE_READ);
    }
}
