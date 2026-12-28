package app.mizan.ledger;

import java.util.UUID;

/**
 * The SSE topic {@code ledger} (r3.md 13, permission {@code ledger:read}): new postings, coalesced per entity to at most
 * one event per {@code app.demo.sse-pacing-ms}. Subscribers re-fetch what they show.
 */
public final class LedgerTopic {

    public static final String NAME = "ledger";
    public static final String REQUIRED_PERMISSION = "ledger:read";

    /** Journals were posted: {@link Posted}. */
    public static final String POSTED = "ledger.posted";

    private LedgerTopic() {
    }

    /** @param journals journals posted since the previous event of this entity */
    public record Posted(UUID entityId, int journals) {
    }
}
