package app.mizan.platform.jobs;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Scheduled platform work in every auth mode: the idempotency-key purge, the daily webhook payload redaction and, in
 * demo mode, the sandbox pool top-up and purge.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
class SchedulingConfiguration {
}
