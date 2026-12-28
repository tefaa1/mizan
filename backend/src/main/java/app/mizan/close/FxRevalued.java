package app.mizan.close;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Payload of {@code FxRevalued} (r2b 4.2).
 *
 * <p>Contract record of the R2 contracts phase (docs/spec/r2-contracts-notes.md): members may be added, never
 * renamed or removed.
 */
public record FxRevalued(
        String periodCode,
        LocalDate asOf,
        String rateKind,
        List<Line> lines) {

    /** One revalued account. */
    public record Line(
            String accountCode,
            String accountSystemKey,
            String txnCurrency,
            long txnBalanceMinor,
            long bookedFunctionalMinor,
            String rate,
            UUID fxRateId,
            long revaluedFunctionalMinor,
            long differenceMinor) {
    }
}
