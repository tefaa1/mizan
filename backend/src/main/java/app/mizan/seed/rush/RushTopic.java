package app.mizan.seed.rush;

import app.mizan.platform.events.EventTopic;
import app.mizan.platform.events.TopicSnapshotProvider;
import app.mizan.platform.security.ConditionalOnDemoMode;
import app.mizan.platform.security.Permissions;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The SSE topic {@code rush} (r3.md 9.3, 9.4; {@code demo:reset}): {@code rush.snapshot} on subscribing, then
 * {@code rush.progress} every second and one {@code rush.completed} (or {@code rush.failed}).
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnDemoMode
class RushTopic {

    static final String NAME = "rush";

    @Bean
    EventTopic rushEventTopic() {
        return EventTopic.requiring(NAME, Permissions.DEMO_RESET);
    }

    @Bean
    TopicSnapshotProvider rushSnapshotProvider(RushStore store) {
        return new TopicSnapshotProvider() {
            @Override
            public String topic() {
                return NAME;
            }

            @Override
            public Object snapshot() {
                return store.state();
            }
        };
    }
}
