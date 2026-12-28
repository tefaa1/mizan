package app.mizan.payables;

import java.util.UUID;

/**
 * Job payload of {@code payables.send-remittance-advice} (r2a 5.1).
 *
 * <p>Contract record of the R2 contracts phase (docs/spec/r2-contracts-notes.md): members may be added, never
 * renamed or removed.
 */
public record SendRemittanceAdvice(
        UUID entityId,
        UUID paymentId) {
}
