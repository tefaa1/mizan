package app.mizan.disputes.internal;

import app.mizan.disputes.ClaimState;
import app.mizan.disputes.ExceptionDraft;
import app.mizan.disputes.ExceptionState;
import app.mizan.disputes.ExceptionType;
import app.mizan.disputes.RecoveryComponent;
import app.mizan.disputes.WriteOffApproved;
import app.mizan.disputes.internal.Rows.ExceptionRow;
import app.mizan.ledger.BusinessEventDraft;
import app.mizan.ledger.BusinessEventTypes;
import app.mizan.ledger.BusinessEvents;
import app.mizan.platform.approvals.ApprovalRef;
import app.mizan.platform.approvals.ApprovalRequestView;
import app.mizan.platform.approvals.ApprovalSubjectTypes;
import app.mizan.platform.approvals.Approvals;
import app.mizan.platform.approvals.OpenApproval;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.money.Money;
import app.mizan.platform.tenancy.TenantContext;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The exception state machine (docs/spec/disputes.md section 6): raising (9.1-9.3), dismissal, expiry, write-off
 * requests and their approval outcomes (9.10).
 */
@Service
public class ExceptionsService {

    private static final Logger log = LoggerFactory.getLogger(ExceptionsService.class);

    static final Set<String> FEE_TYPES = Set.of("DELIVERY", "COD_COLLECTION", "RETURN", "REFUSAL", "WEIGHT_SURCHARGE",
            "OTHER");
    static final int DEFAULT_WINDOW_BD = 20;

    /** What a raise call did. */
    public record RaiseResult(List<UUID> raised, int duplicates) {
    }

    private final DisputesStore store;
    private final Support support;
    private final Approvals approvals;
    private final BusinessEvents events;
    private final ClaimProgress progress;

    ExceptionsService(DisputesStore store, Support support, Approvals approvals, BusinessEvents events,
            ClaimProgress progress) {
        this.store = store;
        this.support = support;
        this.approvals = approvals;
        this.events = events;
        this.progress = progress;
    }

    // --- raising (9.1) --------------------------------------------------------------------------------------------------

    /** Raises the drafts in order; an evidence key that exists (any state) is a duplicate and changes nothing. */
    @Transactional
    public RaiseResult raise(List<ExceptionDraft> drafts) {
        List<UUID> raised = new ArrayList<>();
        int duplicates = 0;
        for (ExceptionDraft draft : drafts) {
            Optional<UUID> id = raiseOne(draft);
            if (id.isPresent()) {
                raised.add(id.get());
            } else {
                duplicates++;
            }
        }
        return new RaiseResult(List.copyOf(raised), duplicates);
    }

    Optional<UUID> raiseOne(ExceptionDraft draft) {
        LocalDate today = support.today();
        JsonNode evidence = draft.evidence() == null ? support.json.createObjectNode() : draft.evidence();
        // component and VAT (9.1 step 2)
        RecoveryComponent component;
        String feeType = null;
        String evidenceFee = evidence.path("feeType").asString(null);
        if (draft.type() == ExceptionType.LOST_PARCEL) {
            component = RecoveryComponent.GOODS;
        } else if (evidenceFee != null || draft.type() == ExceptionType.FEE_OVERCHARGE
                || draft.type() == ExceptionType.WEIGHT_BAND_DISPUTE) {
            component = RecoveryComponent.FEE;
            feeType = evidenceFee != null && FEE_TYPES.contains(evidenceFee) ? evidenceFee
                    : draft.type() == ExceptionType.WEIGHT_BAND_DISPUTE ? "WEIGHT_SURCHARGE" : "OTHER";
        } else {
            component = RecoveryComponent.COD;
        }
        long vat = component == RecoveryComponent.FEE
                ? Math.max(0, Math.min(evidence.path("vatMinor").asLong(0), draft.exposureMinor())) : 0;
        // contract terms (9.1 step 3), liability (9.2), window and deadline (9.3)
        Optional<DisputesStore.Terms> terms = store.terms(draft.entityId(), draft.providerPartyId(),
                draft.triggerDate(), today);
        ObjectNode rule = Liability.resolve(terms.map(DisputesStore.Terms::liability).orElse(null), draft.type());
        Liability.Outcome outcome = Liability.apply(rule, draft.exposureMinor(), evidence);
        if (!outcome.known()) {
            log.warn("Unknown liability rule {} for {}: claimable = exposure", Liability.nameOf(rule),
                    draft.evidenceKey());
        }
        int window = terms.map(t -> t.windowFor(draft.type())).orElse(DEFAULT_WINDOW_BD);
        UUID calendar = terms.map(DisputesStore.Terms::calendarId)
                .orElseGet(() -> store.entityCalendar(draft.entityId()));
        UUID id = Ids.newId();
        Optional<LocalDate> deadline = store.jdbc().sql("""
                        insert into disputes.exception_item (id, tenant_id, entity_id, type, state, evidence_key,
                            provider_party_id, shipment_id, awb, statement_id, statement_line_ids, component, fee_type,
                            currency, exposure_minor, exposure_vat_minor, claimable_minor, liability_rule, contract_id,
                            contract_version, calendar_id, claim_window_bd, trigger_date, deadline_date, raised_on,
                            evidence, version)
                        values (:id, :tenantId, :entityId, :type, 'OPEN', :key, :provider, :shipment,
                                commerce.fn_normalize_awb(cast(:awb as text)), :statement,
                                :lineIds, :component, :feeType, :currency, :exposure, :vat, :claimable,
                                cast(:rule as jsonb), :contractId, :contractVersion, :calendar, :window, :trigger,
                                platform_add_business_days(:calendar, :trigger, :window), :today,
                                cast(:evidence as jsonb), 0)
                        on conflict on constraint exception_item_evidence_key_key do nothing
                        returning deadline_date
                        """)
                .param("id", id).param("tenantId", TenantContext.require()).param("entityId", draft.entityId())
                .param("type", draft.type().name()).param("key", draft.evidenceKey())
                .param("provider", draft.providerPartyId()).param("shipment", draft.shipmentId())
                .param("awb", draft.awb()).param("statement", draft.statementId())
                .param("lineIds", draft.statementLineIds().toArray(UUID[]::new))
                .param("component", component.name()).param("feeType", feeType).param("currency", draft.currency())
                .param("exposure", draft.exposureMinor()).param("vat", vat).param("claimable", statementBorne(draft.type()) ? draft.exposureMinor() : outcome.claimable())
                .param("rule", support.json.writeValueAsString(outcome.rule()))
                .param("contractId", terms.map(DisputesStore.Terms::contractId).orElse(null))
                .param("contractVersion", terms.map(DisputesStore.Terms::version).orElse(null))
                .param("calendar", calendar).param("window", window).param("trigger", draft.triggerDate())
                .param("today", today).param("evidence", support.json.writeValueAsString(evidence))
                .query(LocalDate.class)
                .optional();
        if (deadline.isEmpty()) {
            return Optional.empty();
        }
        support.auditRule(draft.entityId(), "exception.raised", "exception", id,
                "Raised " + draft.type() + " " + (draft.awb() != null ? draft.awb() : draft.evidenceKey()) + ": "
                        + Money.of(draft.exposureMinor(), draft.currency()).format() + " at stake",
                Support.transition(null, ExceptionState.OPEN, "evidenceKey", draft.evidenceKey(),
                        "exposureMinor", draft.exposureMinor(), "claimableMinor", outcome.claimable(),
                        "liabilityRule", Liability.nameOf(outcome.rule()), "claimWindowBd", window,
                        "triggerDate", draft.triggerDate(), "deadlineDate", deadline.get(),
                        "contractId", terms.map(DisputesStore.Terms::contractId).orElse(null)));
        return Optional.of(id);
    }

    /** r2c 7.3: the contract liability rule is about parcels; claimable = exposure for these types. */
    static boolean statementBorne(app.mizan.disputes.ExceptionType type) {
        return type == app.mizan.disputes.ExceptionType.CHARGEBACK
                || type == app.mizan.disputes.ExceptionType.GATEWAY_FEE_MISMATCH;
    }

    // --- dismissal ------------------------------------------------------------------------------------------------------

    @Transactional
    public UUID dismiss(UUID id, UUID entityId, int version, String reason) {
        ExceptionRow e = store.requireException(id, entityId, true);
        Support.checkVersion(version, e.version());
        if (e.type() == app.mizan.disputes.ExceptionType.CHARGEBACK) {
            // r2c 7.3: the money sits on CHARGEBACKS_IN_DISPUTE; only RECOVERED or WRITTEN_OFF closes it
            throw Transitions.illegal(e.state().name(), ExceptionState.DISMISSED.name(),
                    "A chargeback cannot be dismissed: it closes only when recovered or written off.");
        }
        Transitions.require(e.state(), ExceptionState.DISMISSED);
        UUID user = support.userId();
        store.jdbc().sql("""
                        update disputes.exception_item
                        set state = 'DISMISSED', dismissal_reason = :reason, dismissed_by = :user, dismissed_on = :today,
                            version = version + 1, updated_at = :now
                        where id = :id
                        """)
                .param("reason", reason.strip()).param("user", user).param("today", support.today())
                .param("now", store.now()).param("id", id).update();
        support.audit(e.entityId(), "exception.dismissed", "exception", id, "Dismissed " + e.label() + ": " + reason,
                Support.transition(e.state(), ExceptionState.DISMISSED, "reason", reason));
        return id;
    }

    // --- expiry (detector) ----------------------------------------------------------------------------------------------

    /**
     * Expires an OPEN exception, or one held by a DRAFT claim, whose deadline passed before {@code asOf}, and proposes
     * its write-off in the same transaction. Returns true when a write-off approval was opened.
     */
    boolean expire(ExceptionRow e, LocalDate asOf) {
        Transitions.require(e.state(), ExceptionState.EXPIRED);
        if (e.state() == ExceptionState.OPEN && e.type() == ExceptionType.DELIVERED_NOT_REMITTED
                && e.component() == RecoveryComponent.COD && e.awb() != null && e.residualMinor() > 0
                && writableMinor(e) <= 0) {
            // fix M2: the courier remitted the parcel after the exception was raised; nothing is left to claim or
            // write off, so the exception is resolved instead of expiring into a write-off proposal
            String reason = "Remitted by the courier after the exception was raised";
            store.jdbc().sql("""
                            update disputes.exception_item
                            set state = 'DISMISSED', dismissal_reason = :reason, dismissed_by = :user,
                                dismissed_on = :today, version = version + 1, updated_at = :now
                            where id = :id
                            """)
                    .param("reason", reason).param("user", support.systemUserId()).param("today", support.today())
                    .param("now", store.now()).param("id", e.id()).update();
            support.auditRule(e.entityId(), "exception.dismissed", "exception", e.id(),
                    "Dismissed " + e.label() + ": " + reason,
                    Support.transition(e.state(), ExceptionState.DISMISSED, "reason", reason, "asOf", asOf));
            return false;
        }
        if (e.state() == ExceptionState.IN_CLAIM) {
            store.heldLineOf(e.id()).ifPresent(line -> {
                store.jdbc().sql("""
                                update disputes.claim_line set released = 'REMOVED', released_on = :today,
                                    updated_at = :now
                                where id = :id
                                """)
                        .param("today", support.today()).param("now", store.now()).param("id", line.id()).update();
                store.touchClaim(line.claimId());
                support.auditRule(e.entityId(), "claim.line_removed", "claim", line.claimId(),
                        "Removed " + e.label() + " from the draft claim: its claim window passed",
                        Support.transition(null, null, "exceptionId", e.id(), "lineNo", line.lineNo(),
                                "released", "REMOVED"));
            });
        }
        LocalDate expiredOn = store.jdbc().sql("""
                        update disputes.exception_item
                        set state = 'EXPIRED', expired_on = platform_add_business_days(calendar_id, deadline_date, 1),
                            version = version + 1, updated_at = :now
                        where id = :id
                        returning expired_on
                        """)
                .param("now", store.now()).param("id", e.id()).query(LocalDate.class).single();
        support.auditRule(e.entityId(), "exception.expired", "exception", e.id(),
                "The claim window of " + e.label() + " passed on " + e.deadlineDate(),
                Support.transition(e.state(), ExceptionState.EXPIRED, "deadlineDate", e.deadlineDate(),
                        "expiredOn", expiredOn, "asOf", asOf));
        ExceptionRow expired = store.requireException(e.id(), null, true);
        if (writableMinor(expired) <= 0 || expired.component() == RecoveryComponent.GOODS) {
            return false;
        }
        if (!store.hasActivePolicy(expired.entityId(), ApprovalSubjectTypes.WRITE_OFF, support.today())) {
            log.warn("No active WRITE_OFF policy for entity {}: exception {} expired without a write-off proposal",
                    expired.entityId(), expired.id());
            return false;
        }
        if (approvals.findPending(ApprovalSubjectTypes.WRITE_OFF, expired.id()).isPresent()) {
            return false;
        }
        requestWriteOffLocked(expired, support.systemUserId(), "Claim window passed on " + e.deadlineDate(), true);
        return true;
    }

    // --- write-off (9.10) -----------------------------------------------------------------------------------------------

    /** {@code POST /api/exceptions/{id}/write-off-request}: 202 with the exception WRITE_OFF_REQUESTED (or WRITTEN_OFF). */
    @Transactional
    public UUID requestWriteOff(UUID id, UUID entityId, int version, String reason) {
        ExceptionRow e = store.requireException(id, entityId, true);
        Support.checkVersion(version, e.version());
        if (e.state() == ExceptionState.WRITE_OFF_REQUESTED) {
            throw Support.conflict("approval_pending", "A write-off of this exception is already awaiting approval.",
                    Map.of("approvalRequestId", String.valueOf(e.writeOffApprovalId())));
        }
        Transitions.require(e.state(), ExceptionState.WRITE_OFF_REQUESTED);
        if (e.state() == ExceptionState.ACCEPTED) {
            ClaimState claimState = store.heldLineOf(e.id())
                    .flatMap(line -> store.claim(line.claimId(), false)).map(Rows.ClaimRow::state).orElse(null);
            if (claimState != ClaimState.SETTLED && claimState != ClaimState.CLOSED) {
                throw Transitions.illegal(e.state().name(), ExceptionState.WRITE_OFF_REQUESTED.name(),
                        "An accepted line is written off only once its claim is settled.");
            }
        }
        if (writableMinor(e) <= 0) {
            throw Support.conflict("nothing_to_write_off", "Nothing is left to write off on this exception.",
                    Map.of("exceptionId", id.toString()));
        }
        if (e.component() == RecoveryComponent.GOODS) {
            throw Support.conflict("component_not_postable",
                    "Goods losses cannot be written off until the ledger has a posting rule for them.",
                    Map.of("component", "GOODS"));
        }
        if (approvals.findPending(ApprovalSubjectTypes.WRITE_OFF, id).isPresent()) {
            throw Support.conflict("approval_pending", "A write-off of this exception is already awaiting approval.",
                    Map.of("exceptionId", id.toString()));
        }
        requestWriteOffLocked(e, support.userId(), reason.strip(), false);
        return id;
    }

    private void requestWriteOffLocked(ExceptionRow e, UUID maker, String reason, boolean system) {
        long amount = writableMinor(e);
        store.jdbc().sql("""
                        update disputes.exception_item
                        set state = 'WRITE_OFF_REQUESTED', write_off_prior_state = :prior,
                            write_off_requested_minor = :amount, write_off_reason = :reason,
                            write_off_requested_by = :maker, write_off_requested_on = :today, write_off_approval_id = null,
                            version = version + 1, updated_at = :now
                        where id = :id
                        """)
                .param("prior", e.state().name()).param("amount", amount).param("reason", reason)
                .param("maker", maker).param("today", support.today()).param("now", store.now())
                .param("id", e.id()).update();
        Map<String, Object> data = Support.transition(e.state(), ExceptionState.WRITE_OFF_REQUESTED,
                "amountMinor", amount, "currency", e.currency(), "reason", reason);
        String summary = "Requested a write-off of " + Money.of(amount, e.currency()).format() + " on " + e.label();
        if (system) {
            support.auditRule(e.entityId(), "exception.write_off_requested", "exception", e.id(), summary, data);
        } else {
            support.audit(e.entityId(), "exception.write_off_requested", "exception", e.id(), summary, data);
        }
        ObjectNode payload = support.json.createObjectNode();
        payload.put("exceptionId", e.id().toString());
        payload.put("version", e.version() + 1);
        payload.put("type", e.type().name());
        payload.put("evidenceKey", e.evidenceKey());
        payload.put("awb", e.awb());
        payload.put("reason", reason);
        OpenApproval request = new OpenApproval(e.entityId(), ApprovalSubjectTypes.WRITE_OFF, e.id(), maker,
                Money.of(amount, e.currency()), "Write off " + Money.of(amount, e.currency()).format() + " on "
                + e.label(), payload);
        ApprovalRef ref = system ? approvals.openForReview(request) : approvals.open(request);
        store.jdbc().sql("update disputes.exception_item set write_off_approval_id = :approval where id = :id")
                .param("approval", ref.requestId()).param("id", e.id()).update();
    }

    /** WRITE_OFF approved: WRITTEN_OFF, the event, then the claim that last held the exception may close. */
    void writeOffApproved(ApprovalRequestView request) {
        ExceptionRow e = store.exception(request.subjectId(), true).orElse(null);
        if (e == null || e.state() != ExceptionState.WRITE_OFF_REQUESTED || !sameApproval(e, request)) {
            return;
        }
        // fix M2: never more than the Cash-at-courier item still holds (the courier may have remitted since the request)
        long amount = Math.min(e.writeOffRequestedMinor(), writableMinor(e));
        if (amount <= 0) {
            // nothing is left to write off: back to the prior state, as a rejection would, instead of a WRITTEN_OFF
            // exception without a journal
            writeOffRejected(request, "Nothing is left open on the cash-at-courier item " + e.label()
                    + " when the write-off was approved");
            return;
        }
        store.jdbc().sql("""
                        update disputes.exception_item
                        set state = 'WRITTEN_OFF', written_off_minor = written_off_minor + :amount,
                            written_off_on = :today, write_off_approval_id = :approval, version = version + 1,
                            updated_at = :now
                        where id = :id
                        """)
                .param("amount", amount).param("today", support.today()).param("approval", request.id())
                .param("now", store.now()).param("id", e.id()).update();
        String providerCode = support.providerCode(e.providerPartyId());
        WriteOffApproved event = new WriteOffApproved(e.id(), e.awb(), e.component(), amount,
                e.component() == RecoveryComponent.FEE ? e.feeType() : null, providerCode, e.currency());
        events.submit(BusinessEventDraft.of(e.entityId(), BusinessEventTypes.WRITE_OFF_APPROVED, support.today(),
                "disputes", "exception", e.id(), event));
        support.audit(e.entityId(), "exception.written_off", "exception", e.id(),
                "Wrote off " + Money.of(amount, e.currency()).format() + " on " + e.label(),
                Support.transition(ExceptionState.WRITE_OFF_REQUESTED, ExceptionState.WRITTEN_OFF,
                        "amountMinor", amount, "approvalRequestId", request.id(),
                        "eventKey", WriteOffApproved.eventKey(e.id())));
        store.lastClaimOf(e.id()).ifPresent(claimId -> {
            store.requireClaim(claimId, null, true);
            progress.evaluate(claimId);
        });
    }

    /** WRITE_OFF rejected or cancelled: back to the prior state, request columns cleared (the audit keeps them). */
    void writeOffRejected(ApprovalRequestView request, String reason) {
        ExceptionRow e = store.exception(request.subjectId(), true).orElse(null);
        if (e == null || e.state() != ExceptionState.WRITE_OFF_REQUESTED || !sameApproval(e, request)) {
            return;
        }
        ExceptionState prior = e.writeOffPriorState();
        store.jdbc().sql("""
                        update disputes.exception_item
                        set state = :prior, write_off_prior_state = null, write_off_requested_minor = null,
                            write_off_reason = null, write_off_requested_by = null, write_off_requested_on = null,
                            write_off_approval_id = null, version = version + 1, updated_at = :now
                        where id = :id
                        """)
                .param("prior", prior.name()).param("now", store.now()).param("id", e.id()).update();
        support.audit(e.entityId(), "exception.write_off_rejected", "exception", e.id(),
                "The write-off of " + e.label() + " was rejected",
                Support.transition(ExceptionState.WRITE_OFF_REQUESTED, prior, "approvalRequestId", request.id(),
                        "requestedMinor", e.writeOffRequestedMinor(), "reason", reason));
    }

    /**
     * What a write-off may still take: the residual (exposure − recovered − written off), and for a COD exception with
     * an AWB never more than the open debit balance of its {@code SHIPMENT:{awb}} Cash-at-courier item, which the
     * write-off credits. The exposure is frozen when the exception is raised; a later remittance closes the item, and a
     * write-off above it would fail to post (fix M2).
     */
    long writableMinor(ExceptionRow e) {
        long residual = e.residualMinor();
        if (residual <= 0 || e.component() != RecoveryComponent.COD || e.awb() == null) {
            return residual;
        }
        return Math.min(residual, store.openCodBalance(e.entityId(), e.awb()));
    }

    /** True while the exception still waits for this approval (or for none yet: an auto-approval inside open). */
    static boolean sameApproval(ExceptionRow e, ApprovalRequestView request) {
        return e.writeOffApprovalId() == null || e.writeOffApprovalId().equals(request.id());
    }
}
