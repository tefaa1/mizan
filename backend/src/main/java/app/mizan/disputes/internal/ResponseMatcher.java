package app.mizan.disputes.internal;

import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Matches a courier response row to a claim line (docs/spec/disputes.md 9.6): held, undecided lines of the provider's
 * open claims with the same normalized AWB; a claim number narrows it; several candidates prefer the one whose claimed
 * amount equals the row's, then the oldest claim. An amount above the claimed amount is never matched.
 */
public final class ResponseMatcher {

    /** A held, undecided line of an open claim of the provider. */
    public record Candidate(UUID claimId, String claimNumber, LocalDate claimCreatedOn, UUID exceptionId,
            String awbNormalized, long claimedMinor) {
    }

    /** A response row. */
    public record Row(String awbNormalized, String claimNumber, Long claimedMinor, long acceptedMinor) {
    }

    /** The outcome: a candidate or the reason there is none. */
    public record Result(Candidate match, String unmatchedReason) {

        public static Result matched(Candidate candidate) {
            return new Result(candidate, null);
        }

        public static Result unmatched(String reason) {
            return new Result(null, reason);
        }

        public boolean isMatched() {
            return match != null;
        }
    }

    public static final String NO_OPEN_LINE = "NO_OPEN_LINE";
    public static final String CLAIM_NUMBER_MISMATCH = "CLAIM_NUMBER_MISMATCH";
    public static final String ACCEPTED_ABOVE_CLAIMED = "ACCEPTED_ABOVE_CLAIMED";

    private ResponseMatcher() {
    }

    public static Result match(Row row, List<Candidate> candidates) {
        if (row.awbNormalized() == null) {
            return Result.unmatched(NO_OPEN_LINE);
        }
        List<Candidate> byAwb = candidates.stream().filter(c -> row.awbNormalized().equals(c.awbNormalized()))
                .toList();
        if (byAwb.isEmpty()) {
            return Result.unmatched(NO_OPEN_LINE);
        }
        List<Candidate> pool = byAwb;
        if (row.claimNumber() != null && !row.claimNumber().isBlank()) {
            pool = byAwb.stream().filter(c -> c.claimNumber().equalsIgnoreCase(row.claimNumber().strip())).toList();
            if (pool.isEmpty()) {
                return Result.unmatched(CLAIM_NUMBER_MISMATCH);
            }
        }
        Comparator<Candidate> order = Comparator.comparing((Candidate c) -> row.claimedMinor() != null
                        && row.claimedMinor() == c.claimedMinor() ? 0 : 1)
                .thenComparing(Candidate::claimCreatedOn)
                .thenComparing(Candidate::claimNumber);
        Optional<Candidate> best = pool.stream().min(order);
        Candidate chosen = best.orElseThrow();
        if (row.acceptedMinor() > chosen.claimedMinor()) {
            return Result.unmatched(ACCEPTED_ABOVE_CLAIMED);
        }
        return Result.matched(chosen);
    }
}
