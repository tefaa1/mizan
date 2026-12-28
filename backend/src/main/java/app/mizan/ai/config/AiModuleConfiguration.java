package app.mizan.ai.config;

import app.mizan.ai.ConditionalOnAiEnabled;
import app.mizan.platform.events.EventTopic;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Binds the module's configuration and declares the {@code ai-trace} topic. Absent under {@code off}. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnAiEnabled
@EnableConfigurationProperties(AiModuleProperties.class)
class AiModuleConfiguration {

    public static final String TRACE_TOPIC = "ai-trace";

    @Bean
    EventTopic aiTraceTopic() {
        return EventTopic.requiring(TRACE_TOPIC, "ai:read");
    }
}
