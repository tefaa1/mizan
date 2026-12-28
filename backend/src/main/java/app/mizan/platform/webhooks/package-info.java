/**
 * Webhooks: the inbox for connector deliveries ({@link app.mizan.platform.webhooks.WebhookIntake}) and the per-kind
 * SPI ({@link app.mizan.platform.webhooks.WebhookProcessor}).
 *
 * <p>Exposed to the other application modules as the named interface {@code platform-webhooks}.
 */
@NamedInterface("platform-webhooks")
package app.mizan.platform.webhooks;

import org.springframework.modulith.NamedInterface;
