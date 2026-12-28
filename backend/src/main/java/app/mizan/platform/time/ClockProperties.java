package app.mizan.platform.time;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Business clock settings ({@code app.clock.*}).
 *
 * @param cacheTtl    how long a tenant's business date and zone are cached before being re-read
 * @param defaultZone time zone of tenants without a primary legal entity
 */
@ConfigurationProperties("app.clock")
public record ClockProperties(
        @DefaultValue("2s") Duration cacheTtl,
        @DefaultValue("Africa/Cairo") String defaultZone) {
}
