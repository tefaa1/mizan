package app.mizan.ledger.web;

import app.mizan.ledger.LedgerTopic;
import app.mizan.platform.events.EventTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Declares the SSE topic {@code ledger}: subscribers need {@code ledger:read}. */
@Configuration(proxyBeanMethods = false)
class LedgerTopicConfiguration {

    @Bean
    EventTopic ledgerTopic() {
        return EventTopic.requiring(LedgerTopic.NAME, LedgerTopic.REQUIRED_PERMISSION);
    }
}
