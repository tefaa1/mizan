package app.mizan.banking.web;

import app.mizan.banking.MatchingTopic;
import app.mizan.platform.events.EventTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Declares the SSE topic {@code matching} (SPEC 2.9): subscribers need {@code banking:read}. */
@Configuration(proxyBeanMethods = false)
class MatchingTopicConfiguration {

    @Bean
    EventTopic matchingTopic() {
        return EventTopic.requiring(MatchingTopic.NAME, MatchingTopic.REQUIRED_PERMISSION);
    }
}
