package app.mizan.platform.web;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Idempotency keys ({@code app.idempotency.*}).
 *
 * @param retention         stored responses are kept this long (SPEC 2.4: 24 hours)
 * @param waitForConcurrent a request whose key is in flight in another request waits this long for its response,
 *                          then answers 409 {@code idempotency_request_in_progress}
 * @param abandonedAfter    a key reserved this long ago without a response belongs to a request that died; it is
 *                          taken over
 * @param purgeInterval     pause between two runs of the retention purge
 */
@ConfigurationProperties("app.idempotency")
public record IdempotencyProperties(
        @DefaultValue("24h") Duration retention,
        @DefaultValue("5s") Duration waitForConcurrent,
        @DefaultValue("5m") Duration abandonedAfter,
        @DefaultValue("1h") Duration purgeInterval) {
}
