package app.mizan.platform.ai;

import java.util.UUID;

/**
 * SPI of the AI gateway (ADR-014): reports the effective AI status for {@code GET /api/meta/ai}. Exactly one bean may
 * implement it, and only when {@code app.ai.mode} is not {@code off}: the ai module provides it. With the switch off the
 * platform answers {@code {"mode":"off"}} without asking any provider.
 */
public interface AiStatusProvider {

    /** The public status; never null, and never with mode {@link AiMode#OFF} (the switch decides that). */
    AiStatus status();

    /** The status for a signed-in back-office user: {@link #status()} plus the tenant's switch, features and budget. */
    default AiStatus status(UUID tenantId) {
        return status();
    }
}
