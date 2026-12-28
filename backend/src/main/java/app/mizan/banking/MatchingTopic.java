package app.mizan.banking;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * The SSE topic {@code matching} (SPEC 2.9, permission {@code banking:read}): auto-match progress and review-queue
 * changes. Events are published after commit; payloads are small, the workbench re-fetches.
 */
public final class MatchingTopic {

    /** Topic name ({@code GET /api/events?topics=matching}). */
    public static final String NAME = "matching";

    /** Permission a subscriber needs. */
    public static final String REQUIRED_PERMISSION = "banking:read";

    /** After each committed chunk of an auto-match run: {@link AutoMatchProgress}. */
    public static final String AUTO_MATCH_PROGRESS = "auto-match.progress";

    /** A match group was proposed, claimed, released, decided or reversed: {@link QueueChanged}. */
    public static final String QUEUE_CHANGED = "match-queue.changed";

    /** Bank lines were created or categorized by a statement: {@link LinesChanged}. */
    public static final String LINES_CHANGED = "bank-lines.changed";

    /** Match suggestions of a batch of leftovers were decided: {@link SuggestionsChanged}. */
    public static final String SUGGESTIONS_CHANGED = "match-suggestions.changed";

    private MatchingTopic() {
    }

    /**
     * Progress of an auto-match run over one money account (counts of the committed chunk and what remains).
     *
     * @param autoApproved groups approved at once (unique, inside tolerance, below the ceiling)
     * @param proposed     groups waiting in the review queue
     * @param ambiguous    lines with two or more solutions (waiting for a maker)
     * @param categorized  lines categorized by a bank rule
     * @param unmatched    lines left for a manual match
     * @param remaining    UNMATCHED lines of the account not attempted yet in this run
     * @param done         true on the last chunk of the run
     */
    public record AutoMatchProgress(UUID moneyAccountId, int processed, int autoApproved, int proposed, int ambiguous,
            int categorized, int unmatched, int remaining, boolean done) {
    }

    /** A review-queue change of one match group. */
    public record QueueChanged(UUID matchGroupId, UUID moneyAccountId, MatchGroupState state, UUID claimedBy,
            Instant claimExpiresAt, int version) {
    }

    /** A suggestion run finished; the workbench re-fetches the lines. */
    public record SuggestionsChanged(UUID correlationId, List<UUID> bankLineIds) {
    }

    /** A statement's lines arrived (or a rule categorized lines) on a money account. */
    public record LinesChanged(UUID moneyAccountId, UUID statementId, int created, int categorized) {
    }
}
