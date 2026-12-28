package app.mizan.banking;

import java.util.List;
import java.util.UUID;

/**
 * Job payload of {@code payables.payments-unmatched} (r2a 5.1).
 *
 * <p>Contract record of the R2 contracts phase (docs/spec/r2-contracts-notes.md): members may be added, never
 * renamed or removed.
 */
public record ItemsUnmatched(
        UUID entityId,
        UUID matchGroupId,
        List<ItemsMatched.Item> items) {
}
