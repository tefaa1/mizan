package app.mizan.disputes.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import app.mizan.disputes.ClaimLineDecision;
import app.mizan.disputes.ClaimState;
import app.mizan.disputes.ExceptionState;
import app.mizan.disputes.ExceptionType;
import app.mizan.disputes.RecoveryComponent;
import app.mizan.disputes.internal.Rows.ExceptionRow;
import app.mizan.disputes.internal.Rows.LineRow;
import app.mizan.platform.web.DomainException;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * docs/spec/disputes.md 15.3: the claim and exception state machines replaying the R1 tour (steps 10-12) with the
 * pure rules (transition tables, liability, settlement and closing); every illegal step from a visited state is
 * refused with {@code illegal_transition}.
 */
class StateMachineTest {

    static final UUID CLAIM = UUID.randomUUID();

    static ExceptionRow exception(UUID id, ExceptionState state, long exposure, long claimable, long recovered) {
        return new ExceptionRow(id, UUID.randomUUID(), ExceptionType.DELIVERED_NOT_REMITTED, state, "K:" + id,
                UUID.randomUUID(), null, "SW" + id.toString().substring(0, 6), null, List.of(), RecoveryComponent.COD,
                null, "EGP", exposure, 0, claimable, recovered, 0, null, null, null, null, 60,
                LocalDate.of(2026, 10, 4), LocalDate.of(2026, 12, 29), LocalDate.of(2026, 12, 2), null, null, null,
                null, null, null, null, null, null, null, null, null, null, 0);
    }

    static LineRow line(UUID exceptionId, int no, long claimed, ClaimLineDecision decision, long accepted,
            LocalDate rejectionAcceptedOn) {
        return new LineRow(UUID.randomUUID(), CLAIM, exceptionId, no, null, null, claimed, decision, accepted,
                decision == ClaimLineDecision.REJECTED ? "RTS-CONFIRMED" : null,
                decision == null ? null : LocalDate.of(2026, 12, 2), decision == null ? null : "RESPONSE_FILE", null,
                null, rejectionAcceptedOn == null ? null : UUID.randomUUID(), rejectionAcceptedOn, null);
    }

    static void assertIllegalFrom(ClaimState from) {
        for (ClaimState to : ClaimState.values()) {
            if (!Transitions.next(from).contains(to)) {
                assertThatThrownBy(() -> Transitions.require(from, to)).as(from + " -> " + to)
                        .isInstanceOf(DomainException.class)
                        .satisfies(e -> assertThat(((DomainException) e).code()).isEqualTo("illegal_transition"));
            }
        }
    }

    static void assertIllegalFrom(ExceptionState from) {
        for (ExceptionState to : ExceptionState.values()) {
            if (!Transitions.next(from).contains(to)) {
                assertThatThrownBy(() -> Transitions.require(from, to)).as(from + " -> " + to)
                        .isInstanceOf(DomainException.class)
                        .satisfies(e -> assertThat(((DomainException) e).code()).isEqualTo("illegal_transition"));
            }
        }
    }

    ClaimState step(ClaimState from, ClaimState to) {
        assertIllegalFrom(from);
        Transitions.require(from, to);
        return to;
    }

    ExceptionState step(ExceptionState from, ExceptionState to) {
        assertIllegalFrom(from);
        Transitions.require(from, to);
        return to;
    }

    @Test
    void claimStateMachineReplaysTourStepsTenToTwelve() {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        UUID c = UUID.randomUUID();
        var rule = Liability.resolve(LiabilityTest.json("""
                {"DEFAULT": {"rule": "DECLARED_VALUE_CAPPED", "capMinor": 200000}}"""),
                ExceptionType.DELIVERED_NOT_REMITTED);
        long claimableC = Liability.apply(rule, 263200, null).claimable();
        assertThat(claimableC).isEqualTo(200000);

        // step 10: create, submit, acknowledge
        ClaimState claim = ClaimState.DRAFT;
        ExceptionState ea = step(ExceptionState.OPEN, ExceptionState.IN_CLAIM);
        ExceptionState eb = step(ExceptionState.OPEN, ExceptionState.IN_CLAIM);
        ExceptionState ec = step(ExceptionState.OPEN, ExceptionState.IN_CLAIM);
        claim = step(claim, ClaimState.SUBMITTED);
        claim = step(claim, ClaimState.ACKNOWLEDGED);

        // step 11: the response decides 2 ACCEPTED, 1 REJECTED
        ea = step(ea, ExceptionState.ACCEPTED);
        eb = step(eb, ExceptionState.ACCEPTED);
        ec = step(ec, ExceptionState.REJECTED);
        claim = step(claim, ClaimState.RESPONDED);
        List<LineRow> lines = List.of(line(a, 1, 90600, ClaimLineDecision.ACCEPTED, 90600, null),
                line(b, 2, 77700, ClaimLineDecision.ACCEPTED, 77700, null),
                line(c, 3, claimableC, ClaimLineDecision.REJECTED, 0, null));
        Map<UUID, ExceptionRow> before = new LinkedHashMap<>();
        before.put(a, exception(a, ea, 90600, 90600, 0));
        before.put(b, exception(b, eb, 77700, 77700, 0));
        before.put(c, exception(c, ec, 263200, claimableC, 0));
        assertThat(ClaimProgress.settles(lines, before)).isFalse();

        // the credit note of 1,683.00 auto-allocates 906.00 + 777.00 -> RECOVERED, the claim SETTLED
        long outstanding = lines.stream().mapToLong(l -> ClaimsService.outstanding(l, before.get(l.exceptionId())))
                .sum();
        assertThat(outstanding).isEqualTo(168300);
        ea = step(ea, ExceptionState.RECOVERED);
        eb = step(eb, ExceptionState.RECOVERED);
        Map<UUID, ExceptionRow> after = new LinkedHashMap<>();
        after.put(a, exception(a, ea, 90600, 90600, 90600));
        after.put(b, exception(b, eb, 77700, 77700, 77700));
        after.put(c, exception(c, ec, 263200, claimableC, 0));
        assertThat(ClaimProgress.settles(lines, after)).isTrue();
        claim = step(claim, ClaimState.SETTLED);
        assertThat(ClaimProgress.closes(lines, after)).isFalse();

        // the finance manager accepts the RTS-CONFIRMED rejection -> CLOSED
        List<LineRow> accepted = List.of(lines.get(0), lines.get(1),
                line(c, 3, claimableC, ClaimLineDecision.REJECTED, 0, LocalDate.of(2026, 12, 2)));
        assertThat(ClaimProgress.closes(accepted, after)).isTrue();
        claim = step(claim, ClaimState.CLOSED);
        assertThat(Transitions.next(claim)).isEmpty();
        assertIllegalFrom(claim);
    }

    @Test
    void exceptionStateMachineCoversExpiryWriteOffDismissalAndReclaim() {
        // step 12: the Nile overcharge expires and is proposed for write-off, then approved
        ExceptionState nile = step(ExceptionState.OPEN, ExceptionState.EXPIRED);
        nile = step(nile, ExceptionState.WRITE_OFF_REQUESTED);
        assertThat(step(nile, ExceptionState.WRITTEN_OFF)).isEqualTo(ExceptionState.WRITTEN_OFF);
        assertThat(Transitions.next(ExceptionState.WRITTEN_OFF)).isEmpty();
        // a rejected write-off returns to the prior state
        assertThat(Transitions.allowed(ExceptionState.WRITE_OFF_REQUESTED, ExceptionState.EXPIRED)).isTrue();
        assertThat(Transitions.allowed(ExceptionState.WRITE_OFF_REQUESTED, ExceptionState.REJECTED)).isTrue();
        // dismissal is terminal and only from OPEN
        assertThat(step(ExceptionState.OPEN, ExceptionState.DISMISSED)).isEqualTo(ExceptionState.DISMISSED);
        assertThat(Transitions.next(ExceptionState.DISMISSED)).isEmpty();
        assertThat(Transitions.allowed(ExceptionState.IN_CLAIM, ExceptionState.DISMISSED)).isFalse();
        // withdrawal releases the line: IN_CLAIM -> OPEN, and it can be claimed again
        ExceptionState held = step(ExceptionState.OPEN, ExceptionState.IN_CLAIM);
        held = step(held, ExceptionState.OPEN);
        assertThat(step(held, ExceptionState.IN_CLAIM)).isEqualTo(ExceptionState.IN_CLAIM);
        // nothing leaves OPEN for RECOVERED or WRITTEN_OFF directly
        assertThat(Transitions.allowed(ExceptionState.OPEN, ExceptionState.WRITE_OFF_REQUESTED)).isFalse();
        assertThat(Transitions.allowed(ExceptionState.OPEN, ExceptionState.RECOVERED)).isFalse();
    }

    @Test
    void aClaimWithNothingAcceptedSettlesOnlyWhenEveryLineIsClosable() {
        UUID a = UUID.randomUUID();
        List<LineRow> rejected = List.of(line(a, 1, 1000, ClaimLineDecision.REJECTED, 0, null));
        assertThat(ClaimProgress.settles(rejected, Map.of(a, exception(a, ExceptionState.REJECTED, 1000, 1000, 0))))
                .isFalse();
        assertThat(ClaimProgress.settles(rejected, Map.of(a, exception(a, ExceptionState.WRITTEN_OFF, 1000, 1000,
                0)))).isTrue();
        List<LineRow> undecided = List.of(line(a, 1, 1000, null, 0, null));
        assertThat(ClaimProgress.settles(undecided, Map.of(a, exception(a, ExceptionState.IN_CLAIM, 1000, 1000, 0))))
                .isFalse();
    }

    @Test
    void aPartialLineClosesOnceItsAcceptedPartIsRecoveredAndTheRestAccepted() {
        UUID a = UUID.randomUUID();
        LineRow open = line(a, 1, 1000, ClaimLineDecision.PARTIAL, 600, LocalDate.of(2026, 12, 3));
        assertThat(ClaimProgress.closes(List.of(open), Map.of(a, exception(a, ExceptionState.PARTIAL, 1000, 1000,
                0)))).isFalse();
        assertThat(ClaimProgress.closes(List.of(open), Map.of(a, exception(a, ExceptionState.PARTIAL, 1000, 1000,
                600)))).isTrue();
    }
}
