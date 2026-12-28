package app.mizan.platform.events;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Server-Sent Events settings ({@code app.events.*}).
 *
 * @param heartbeatInterval   a comment line is sent this often so proxies keep the connection open
 * @param emitterTimeout      a browser stream is closed after this long at the latest (sooner when its session expires);
 *                            the browser reconnects and gets a fresh snapshot
 * @param queueCapacity       events buffered per subscriber; a subscriber that falls this far behind is disconnected
 * @param maxStreamsPerTenant concurrent streams allowed per tenant
 * @param maxStreamsPerUser   concurrent browser streams allowed per user (one per open tab), so a single user cannot
 *                            use up the tenant's streams
 * @param clientRetry         reconnect delay suggested to the browser
 */
@ConfigurationProperties("app.events")
public record EventProperties(
        @DefaultValue("15s") Duration heartbeatInterval,
        @DefaultValue("30m") Duration emitterTimeout,
        @DefaultValue("1000") int queueCapacity,
        @DefaultValue("50") int maxStreamsPerTenant,
        @DefaultValue("10") int maxStreamsPerUser,
        @DefaultValue("3s") Duration clientRetry) {

    public static EventProperties defaults() {
        return new EventProperties(Duration.ofSeconds(15), Duration.ofMinutes(30), 1000, 50, 10,
                Duration.ofSeconds(3));
    }
}
