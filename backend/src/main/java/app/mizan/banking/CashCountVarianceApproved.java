package app.mizan.banking;

import java.time.LocalDate;
import java.util.UUID;

/**
 * Payload of {@code CashCountVarianceApproved} (r2a 4.2).
 *
 * <p>Contract record of the R2 contracts phase (docs/spec/r2-contracts-notes.md): members may be added, never
 * renamed or removed.
 */
public record CashCountVarianceApproved(
        UUID statementId,
        String number,
        UUID moneyAccountId,
        UUID ledgerAccountId,
        LocalDate countedOn,
        long varianceMinor) {
}
