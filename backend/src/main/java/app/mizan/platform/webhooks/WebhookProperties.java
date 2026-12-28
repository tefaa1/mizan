package app.mizan.platform.webhooks;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.util.unit.DataSize;

/**
 * Webhook intake ({@code app.webhooks.*}).
 *
 * @param maxBodySize        larger deliveries are refused with 413
 * @param timestampTolerance deliveries timestamped further from real time are refused (replay protection)
 * @param rateLimit          token bucket per connector, spent only by deliveries whose signature verified
 * @param clientFailureLimit token bucket per client address, spent by every rejected delivery (unknown connector, bad
 *                           signature or headers, stale timestamp, too large); an exhausted client is refused with 429
 *                           before any work
 * @param payloadRetention   how long the raw payload of a final delivery (PROCESSED, DUPLICATE, FAILED) is kept before
 *                           the daily job {@code platform.redact-webhook-payloads} replaces it with
 *                           {@code {"redacted": true}} (store deliveries carry customer names, phones and addresses);
 *                           real time, at least a day
 */
@ConfigurationProperties("app.webhooks")
public record WebhookProperties(
        @DefaultValue("1MB") DataSize maxBodySize,
        @DefaultValue("5m") Duration timestampTolerance,
        @DefaultValue RateLimit rateLimit,
        @DefaultValue("30d") Duration payloadRetention,
        @DefaultValue FailureLimit clientFailureLimit) {

    public WebhookProperties {
        if (payloadRetention != null && payloadRetention.compareTo(Duration.ofDays(1)) < 0) {
            throw new IllegalArgumentException("app.webhooks.payload-retention must be at least 1d (got "
                    + payloadRetention + ")");
        }
    }

    /** At most {@code capacity} deliveries at once per connector, refilled at {@code capacity} per {@code period}. */
    public record RateLimit(@DefaultValue("300") int capacity, @DefaultValue("1m") Duration period) {
    }

    /**
     * At most {@code capacity} rejected deliveries at once per client address, refilled at {@code capacity} per
     * {@code period}.
     */
    public record FailureLimit(@DefaultValue("60") int capacity, @DefaultValue("1m") Duration period) {
    }
}
