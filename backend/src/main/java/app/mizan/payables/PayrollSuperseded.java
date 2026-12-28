package app.mizan.payables;

import java.util.UUID;

/**
 * Payload of {@code PayrollSuperseded} (r2a 4.2).
 *
 * <p>Contract record of the R2 contracts phase (docs/spec/r2-contracts-notes.md): members may be added, never
 * renamed or removed.
 */
public record PayrollSuperseded(
        UUID statementId,
        UUID supersededByStatementId,
        String periodCode) {
}
