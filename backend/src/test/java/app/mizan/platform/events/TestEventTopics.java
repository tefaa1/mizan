package app.mizan.platform.events;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

/**
 * Declares a topic that needs a permission, as business modules will ({@code orders}, for holders of
 * {@code orders:read}), so the event-stream tests can cover topic authorization before any such module exists. Part of
 * the shared test context ({@code @PlatformDataTest} and {@code @PlatformWebTest} both import it).
 */
@TestConfiguration(proxyBeanMethods = false)
public class TestEventTopics {

    public static final String ORDERS = "orders";
    public static final String ORDERS_READ = "orders:read";

    @Bean
    EventTopic ordersTestTopic() {
        return EventTopic.requiring(ORDERS, ORDERS_READ);
    }
}
