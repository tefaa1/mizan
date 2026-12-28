package app.mizan.disputes.internal;

import app.mizan.disputes.ClaimLineDecision;
import app.mizan.disputes.ClaimState;
import app.mizan.disputes.ExceptionState;
import app.mizan.disputes.internal.Rows.ClaimRow;
import app.mizan.disputes.internal.Rows.ExceptionRow;
import app.mizan.disputes.internal.Rows.LineRow;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/**
 * The claim-side rules shared by the commands, the response job and the approval handlers: line decisions with the
 * implied claim transitions (sections 6-7), recovered exceptions, and settlement and closing (9.12). Callers hold the
 * claim's row lock.
 */
@Component
class ClaimProgress {

    private final DisputesStore store;
    private final Support support;

    ClaimProgress(DisputesStore store, Support support) {
        this.store = store;
        this.support = support;
    }

    /**
     * Records a provider decision on a held, undecided line and moves the exception (IN_CLAIM to ACCEPTED, PARTIAL or
     * REJECTED). The accepted amount decides the decision when it disagrees with the label: 0 is REJECTED, the claimed
     * amount ACCEPTED, anything between PARTIAL.
     */
    ClaimLineDecision decide(ClaimRow claim, LineRow line, long acceptedMinor, String reasonCode, LocalDate decidedOn,
            String source, UUID responseStatementId, UUID responseLineId, boolean asRule) {
        ExceptionRow e = store.lockExceptions(List.of(line.exceptionId())).getFirst();
        ClaimLineDecision decision = acceptedMinor <= 0 ? ClaimLineDecision.REJECTED
                : acceptedMinor >= line.claimedMinor() ? ClaimLineDecision.ACCEPTED : ClaimLineDecision.PARTIAL;
        long accepted = switch (decision) {
            case REJECTED -> 0;
            case ACCEPTED -> line.claimedMinor();
            case PARTIAL -> acceptedMinor;
        };
        ExceptionState to = ExceptionState.valueOf(decision.name());
        Transitions.require(e.state(), to);
        store.jdbc().sql("""
                        update disputes.claim_line
                        set decision = :decision, accepted_minor = :accepted, reason_code = :reason,
                            decided_on = :decidedOn, decision_source = :source, response_statement_id = :statementId,
                            response_line_id = :lineId, updated_at = :now
                        where id = :id and decision is null and released is null
                        """)
                .param("decision", decision.name()).param("accepted", accepted).param("reason", reasonCode)
                .param("decidedOn", decidedOn).param("source", source).param("statementId", responseStatementId)
                .param("lineId", responseLineId).param("now", store.now()).param("id", line.id()).update();
        store.bumpException(e.id(), to);
        Map<String, Object> data = Support.transition(e.state(), to, "claimId", claim.id(), "decision", decision,
                "claimedMinor", line.claimedMinor(), "acceptedMinor", accepted, "reasonCode", reasonCode,
                "source", source, "decidedOn", decidedOn);
        String summary = "The provider " + decision.name().toLowerCase() + " " + e.label() + " on claim "
                + claim.number() + (reasonCode == null ? "" : " (" + reasonCode + ")");
        if (asRule) {
            support.auditRule(e.entityId(), "exception.decided", "exception", e.id(), summary, data);
        } else {
            support.audit(e.entityId(), "exception.decided", "exception", e.id(), summary, data);
        }
        return decision;
    }

    /**
     * Moves the claim to RESPONDED after a decision: SUBMITTED first becomes ACKNOWLEDGED (an answer implies an
     * acknowledgement, dated {@code answeredOn}), then ACKNOWLEDGED or ESCALATED becomes RESPONDED. Returns the claim
     * as it is now.
     */
    ClaimRow responded(ClaimRow claim, LocalDate answeredOn, String providerReference) {
        ClaimRow current = claim;
        if (current.state() == ClaimState.SUBMITTED) {
            LocalDate ack = answeredOn == null || answeredOn.isBefore(current.submittedOn()) ? current.submittedOn()
                    : answeredOn;
            store.jdbc().sql("""
                            update disputes.claim
                            set state = 'ACKNOWLEDGED', acknowledged_on = :ack,
                                provider_reference = coalesce(provider_reference, :reference),
                                version = version + 1, updated_at = :now
                            where id = :id
                            """)
                    .param("ack", ack).param("reference", providerReference).param("now", store.now())
                    .param("id", current.id()).update();
            support.auditRule(current.entityId(), "claim.acknowledged", "claim", current.id(),
                    "Claim " + current.number() + " acknowledged by the provider's answer",
                    Support.transition(ClaimState.SUBMITTED, ClaimState.ACKNOWLEDGED, "acknowledgedOn", ack,
                            "providerReference", providerReference, "implied", true));
            current = store.requireClaim(current.id(), null, false);
        }
        if (current.state() == ClaimState.ACKNOWLEDGED || current.state() == ClaimState.ESCALATED) {
            ClaimState from = current.state();
            store.jdbc().sql("""
                            update disputes.claim
                            set state = 'RESPONDED', responded_on = :today,
                                provider_reference = coalesce(provider_reference, :reference),
                                version = version + 1, updated_at = :now
                            where id = :id
                            """)
                    .param("today", support.today()).param("reference", providerReference)
                    .param("now", store.now()).param("id", current.id()).update();
            support.auditRule(current.entityId(), "claim.responded", "claim", current.id(),
                    "The provider answered claim " + current.number(),
                    Support.transition(from, ClaimState.RESPONDED, "respondedOn", support.today()));
            current = store.requireClaim(current.id(), null, false);
        }
        return current;
    }

    /**
     * Moves every held ACCEPTED or PARTIAL exception whose accepted amount is recovered (and, for PARTIAL, whose
     * refusal of the rest is accepted) to RECOVERED.
     */
    void markRecovered(ClaimRow claim, boolean asRule) {
        List<LineRow> held = store.heldLines(claim.id());
        Map<UUID, ExceptionRow> exceptions = store.lockExceptions(held.stream().map(LineRow::exceptionId).toList())
                .stream().collect(Collectors.toMap(ExceptionRow::id, Function.identity()));
        for (LineRow line : held) {
            ExceptionRow e = exceptions.get(line.exceptionId());
            boolean due = (e.state() == ExceptionState.ACCEPTED && e.recoveredMinor() >= line.acceptedMinor())
                    || (e.state() == ExceptionState.PARTIAL && e.recoveredMinor() >= line.acceptedMinor()
                    && line.refusalAccepted());
            if (!due) {
                continue;
            }
            store.jdbc().sql("""
                            update disputes.exception_item
                            set state = 'RECOVERED', recovered_on = :today, version = version + 1, updated_at = :now
                            where id = :id
                            """)
                    .param("today", support.today()).param("now", store.now()).param("id", e.id()).update();
            Map<String, Object> data = Support.transition(e.state(), ExceptionState.RECOVERED, "claimId", claim.id(),
                    "recoveredMinor", e.recoveredMinor(), "acceptedMinor", line.acceptedMinor());
            String summary = "Recovered " + e.label() + " on claim " + claim.number();
            if (asRule) {
                support.auditRule(e.entityId(), "exception.recovered", "exception", e.id(), summary, data);
            } else {
                support.audit(e.entityId(), "exception.recovered", "exception", e.id(), summary, data);
            }
        }
    }

    /** Settlement and closing (9.12), in that order; the claim row must be locked by the caller. */
    void evaluate(UUID claimId) {
        ClaimRow claim = store.requireClaim(claimId, null, false);
        List<LineRow> held = store.heldLines(claimId);
        if (held.isEmpty()) {
            return;
        }
        Map<UUID, ExceptionRow> exceptions = store.lockExceptions(held.stream().map(LineRow::exceptionId).toList())
                .stream().collect(Collectors.toMap(ExceptionRow::id, Function.identity()));
        if (claim.state() == ClaimState.RESPONDED || claim.state() == ClaimState.NEGOTIATING) {
            if (settles(held, exceptions)) {
                store.jdbc().sql("""
                                update disputes.claim set state = 'SETTLED', settled_on = :today, version = version + 1,
                                    updated_at = :now
                                where id = :id
                                """)
                        .param("today", support.today()).param("now", store.now()).param("id", claimId).update();
                support.auditRule(claim.entityId(), "claim.settled", "claim", claimId,
                        "Claim " + claim.number() + " settled: every accepted amount is recovered",
                        Support.transition(claim.state(), ClaimState.SETTLED, "settledOn", support.today(),
                                "acceptedMinor", held.stream().mapToLong(LineRow::acceptedMinor).sum()));
                claim = store.requireClaim(claimId, null, false);
            }
        }
        if (claim.state() == ClaimState.SETTLED && closes(held, exceptions)) {
            store.jdbc().sql("""
                            update disputes.claim set state = 'CLOSED', closed_on = :today, version = version + 1,
                                updated_at = :now
                            where id = :id
                            """)
                    .param("today", support.today()).param("now", store.now()).param("id", claimId).update();
            support.auditRule(claim.entityId(), "claim.closed", "claim", claimId,
                    "Claim " + claim.number() + " closed: every line is resolved",
                    Support.transition(ClaimState.SETTLED, ClaimState.CLOSED, "closedOn", support.today()));
        }
    }

    /** 9.12 settlement: every held line decided, accepted amounts recovered, and something accepted or all closable. */
    static boolean settles(List<LineRow> held, Map<UUID, ExceptionRow> exceptions) {
        long accepted = 0;
        boolean allClosable = true;
        for (LineRow line : held) {
            ExceptionRow e = exceptions.get(line.exceptionId());
            if (!line.decided()) {
                return false;
            }
            if ((line.decision() == ClaimLineDecision.ACCEPTED || line.decision() == ClaimLineDecision.PARTIAL)
                    && e.recoveredMinor() < line.acceptedMinor()) {
                return false;
            }
            accepted += line.acceptedMinor();
            allClosable &= e.state().closable();
        }
        return accepted > 0 || allClosable;
    }

    /** 9.12 closing: each held line is recovered, written off, expired, or a refusal the finance manager accepted. */
    static boolean closes(List<LineRow> held, Map<UUID, ExceptionRow> exceptions) {
        for (LineRow line : held) {
            ExceptionRow e = exceptions.get(line.exceptionId());
            if (e.state().closable()) {
                continue;
            }
            boolean refusalDone = line.refusalAccepted()
                    && (line.decision() == ClaimLineDecision.REJECTED
                    || (line.decision() == ClaimLineDecision.PARTIAL && e.recoveredMinor() >= line.acceptedMinor()));
            if (!refusalDone) {
                return false;
            }
        }
        return true;
    }
}
