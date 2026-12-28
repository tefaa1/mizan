package app.mizan.banking;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Job payload of {@code payables.payments-matched} (r2a 5.1).
 *
 * <p>Contract record of the R2 contracts phase (docs/spec/r2-contracts-notes.md): members may be added, never
 * renamed or removed.
 */
public record ItemsMatched(
        UUID entityId,
        UUID matchGroupId,
        UUID moneyAccountId,
        LocalDate valueDate,
        List<Item> items) {

    /** One matched payables item. */
    public record Item(
            String openItemKey,
            String currency,
            long amountMinor) {
    }
}
