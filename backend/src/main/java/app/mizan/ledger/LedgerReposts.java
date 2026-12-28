package app.mizan.ledger;

import java.time.LocalDate;
import java.util.UUID;

/**
 * R1's repost mechanism (docs/spec/ledger.md 9.9, ADR-004) for the {@code postingrules.repost} job (r2b 5): for each
 * POSTED event of an OPEN period with a document date on or after {@code effectiveFrom} whose live journal used another
 * ruleset, the live journal is reversed (source {@code postingrules / repost / {eventId}}, no business event) and the
 * event goes back to PENDING; the posting worker posts generation n + 1 with the ruleset now effective.
 */
public interface LedgerReposts {

    /** What one call did. */
    record Result(int reposted, int unchanged, int skippedClosed, int failed) {
    }

    /** One batch of at most {@code limit} events in the caller's transaction. */
    Result repostBatch(UUID entityId, UUID periodId, UUID rulesetId, LocalDate effectiveFrom, int limit);
}
