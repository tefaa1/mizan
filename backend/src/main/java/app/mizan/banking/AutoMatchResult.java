package app.mizan.banking;

/**
 * What one auto-match pass did on a money account.
 *
 * @param processed    lines attempted
 * @param autoApproved groups approved at once
 * @param proposed     groups waiting for a checker
 * @param ambiguous    ambiguous groups waiting for a maker
 * @param categorized  lines categorized by a bank rule
 * @param unmatched    lines left UNMATCHED
 * @param remaining    UNMATCHED lines not attempted yet (another chunk follows)
 */
public record AutoMatchResult(int processed, int autoApproved, int proposed, int ambiguous, int categorized,
        int unmatched, int remaining, long elapsedMillis) {
}
