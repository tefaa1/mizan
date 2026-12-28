package app.mizan.commerce;

import java.util.UUID;

/**
 * Payload of {@code RefundCancelled} (r2a 4.2).
 *
 * <p>Contract record of the R2 contracts phase (docs/spec/r2-contracts-notes.md): members may be added, never
 * renamed or removed.
 */
public record RefundCancelled(
        UUID refundId,
        String reversesEventKey,
        String reason) {
}
