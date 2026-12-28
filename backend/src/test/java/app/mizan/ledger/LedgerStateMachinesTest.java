package app.mizan.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import app.mizan.ledger.internal.GoLiveTransitions;
import app.mizan.platform.entity.GoLiveState;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The ledger's state machines (docs/spec/ledger.md 6), replaying the R1 tour's transitions (PRODUCT 11, tour steps 2
 * and 14) and refusing the ones that do not exist. The build phase drives the same machines through the services.
 */
class LedgerStateMachinesTest {

    @Test
    void theTourTakesTheGoLiveFromImportedToPosted() {
        // the seed leaves EG01 IMPORTED; step 2: tie-outs, approval, the opening journal posts
        List<GoLiveState> tour = List.of(GoLiveState.NOT_STARTED, GoLiveState.IMPORTED, GoLiveState.TIED_OUT,
                GoLiveState.APPROVED, GoLiveState.POSTED);
        for (int i = 1; i < tour.size(); i++) {
            assertThat(GoLiveTransitions.allowed(tour.get(i - 1), tour.get(i))).as(tour.get(i - 1) + " -> " + tour.get(i))
                    .isTrue();
        }
        // a replaced file sends the go-live back to IMPORTED before the approval, never after
        assertThat(GoLiveTransitions.allowed(GoLiveState.TIED_OUT, GoLiveState.IMPORTED)).isTrue();
        assertThat(GoLiveTransitions.allowed(GoLiveState.IMPORTED, GoLiveState.IMPORTED)).isTrue();
        assertThat(GoLiveTransitions.allowed(GoLiveState.APPROVED, GoLiveState.IMPORTED)).isFalse();
        assertThat(GoLiveTransitions.acceptsFiles(GoLiveState.APPROVED)).isFalse();
        assertThat(GoLiveTransitions.acceptsFiles(GoLiveState.TIED_OUT)).isTrue();
        // no shortcuts
        assertThat(GoLiveTransitions.allowed(GoLiveState.IMPORTED, GoLiveState.APPROVED)).isFalse();
        assertThat(GoLiveTransitions.allowed(GoLiveState.NOT_STARTED, GoLiveState.TIED_OUT)).isFalse();
        assertThat(GoLiveTransitions.next(GoLiveState.POSTED)).isEmpty();
    }

    @Test
    void theOpeningPeriodClosesWhenTheGoLivePostsAndRegularPeriodsFollowTheCloseCycle() {
        assertThat(PeriodStatus.OPEN.canMoveTo(PeriodStatus.CLOSED)).isTrue();          // OPENING at go-live
        assertThat(PeriodStatus.OPEN.canMoveTo(PeriodStatus.SOFT_CLOSED)).isTrue();
        assertThat(PeriodStatus.SOFT_CLOSED.canMoveTo(PeriodStatus.CLOSED)).isTrue();
        assertThat(PeriodStatus.CLOSED.canMoveTo(PeriodStatus.REOPENED)).isTrue();
        assertThat(PeriodStatus.REOPENED.canMoveTo(PeriodStatus.CLOSED)).isTrue();
        assertThat(PeriodStatus.CLOSED.canMoveTo(PeriodStatus.OPEN)).isFalse();
        assertThat(PeriodStatus.REOPENED.canMoveTo(PeriodStatus.OPEN)).isFalse();
        assertThat(PeriodStatus.SOFT_CLOSED.canMoveTo(PeriodStatus.OPEN)).isFalse();
        assertThat(PeriodStatus.REOPENED.acceptsEventPostings()).isTrue();
        assertThat(PeriodStatus.SOFT_CLOSED.acceptsEventPostings()).isFalse();
        assertThat(PeriodStatus.CLOSED.acceptsEventPostings()).isFalse();
    }

    @Test
    void businessEventsPostFailRetryAndRepost() {
        // the tour: every event goes PENDING -> POSTED
        assertThat(BusinessEventStatus.PENDING.canMoveTo(BusinessEventStatus.POSTED)).isTrue();
        assertThat(BusinessEventStatus.PENDING.canMoveTo(BusinessEventStatus.FAILED)).isTrue();
        assertThat(BusinessEventStatus.FAILED.canMoveTo(BusinessEventStatus.PENDING)).isTrue();
        assertThat(BusinessEventStatus.POSTED.canMoveTo(BusinessEventStatus.PENDING)).isTrue();
        assertThat(BusinessEventStatus.POSTED.canMoveTo(BusinessEventStatus.FAILED)).isFalse();
        assertThat(BusinessEventStatus.FAILED.canMoveTo(BusinessEventStatus.POSTED)).isFalse();
    }
}
