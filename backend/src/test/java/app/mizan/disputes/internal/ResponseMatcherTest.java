package app.mizan.disputes.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** docs/spec/disputes.md 9.6 (ResponseRowMatcherTest of 15.2). */
class ResponseMatcherTest {

    static final UUID OLD = UUID.randomUUID();
    static final UUID NEW = UUID.randomUUID();

    static ResponseMatcher.Candidate candidate(UUID claim, String number, LocalDate created, String awb, long claimed) {
        return new ResponseMatcher.Candidate(claim, number, created, UUID.randomUUID(), awb, claimed);
    }

    final List<ResponseMatcher.Candidate> candidates = List.of(
            candidate(OLD, "CLM-2026-0001", LocalDate.of(2026, 11, 1), "SW40319948", 90600),
            candidate(NEW, "CLM-2026-0002", LocalDate.of(2026, 12, 2), "SW40319948", 50000),
            candidate(NEW, "CLM-2026-0002", LocalDate.of(2026, 12, 2), "SW40320058", 200000));

    @Test
    void matchesByAwbPreferringTheEqualClaimedAmountThenTheOldestClaim() {
        assertThat(ResponseMatcher.match(new ResponseMatcher.Row("SW40319948", null, 50000L, 50000), candidates)
                .match().claimId()).isEqualTo(NEW);
        assertThat(ResponseMatcher.match(new ResponseMatcher.Row("SW40319948", null, null, 100), candidates)
                .match().claimId()).isEqualTo(OLD);
        assertThat(ResponseMatcher.match(new ResponseMatcher.Row("SW40320058", null, 200000L, 0), candidates)
                .isMatched()).isTrue();
    }

    @Test
    void aClaimNumberNarrowsTheMatch() {
        assertThat(ResponseMatcher.match(new ResponseMatcher.Row("SW40319948", "clm-2026-0002", null, 100),
                candidates).match().claimNumber()).isEqualTo("CLM-2026-0002");
        assertThat(ResponseMatcher.match(new ResponseMatcher.Row("SW40319948", "CLM-2026-0099", null, 100),
                candidates).unmatchedReason()).isEqualTo(ResponseMatcher.CLAIM_NUMBER_MISMATCH);
    }

    @Test
    void unmatchedRowsSayWhy() {
        assertThat(ResponseMatcher.match(new ResponseMatcher.Row("NE000", null, null, 1), candidates)
                .unmatchedReason()).isEqualTo(ResponseMatcher.NO_OPEN_LINE);
        assertThat(ResponseMatcher.match(new ResponseMatcher.Row(null, null, null, 1), candidates)
                .unmatchedReason()).isEqualTo(ResponseMatcher.NO_OPEN_LINE);
        assertThat(ResponseMatcher.match(new ResponseMatcher.Row("SW40320058", null, 200000L, 200001), candidates)
                .unmatchedReason()).isEqualTo(ResponseMatcher.ACCEPTED_ABOVE_CLAIMED);
    }
}
