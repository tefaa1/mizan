package app.mizan.ledger;

import java.util.List;
import java.util.UUID;

/**
 * Job payload of {@code profitability.events-posted} (r2c 5).
 *
 * <p>Contract record of the R2 contracts phase (docs/spec/r2-contracts-notes.md): members may be added, never
 * renamed or removed.
 */
public record EventsPosted(
        UUID entityId,
        List<UUID> businessEventIds) {
}
