package app.mizan.postingrules;

import java.util.UUID;

/**
 * Job payload of {@code postingrules.repost} (r2b 5).
 *
 * <p>Contract record of the R2 contracts phase (docs/spec/r2-contracts-notes.md): members may be added, never
 * renamed or removed.
 */
public record RepostPeriod(
        UUID entityId,
        UUID rulesetId,
        UUID periodId) {
}
