package app.mizan.settlement.internal;

import app.mizan.disputes.DisputesJobs;
import app.mizan.disputes.RaiseExceptions;
import app.mizan.intake.IntakeJobs;
import app.mizan.intake.StatementState;
import app.mizan.intake.TransitionStatement;
import app.mizan.ledger.BusinessEventDraft;
import app.mizan.ledger.BusinessEvents;
import app.mizan.ledger.OpenItemKeys;
import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.jobs.JobQueue;
import app.mizan.settlement.LineRole;
import app.mizan.settlement.RemittanceVerified;
import app.mizan.settlement.StatementRevised;
import app.mizan.settlement.internal.EventAssembler.Posted;
import app.mizan.settlement.internal.Model.Line;
import app.mizan.settlement.internal.Model.PredecessorLine;
import app.mizan.settlement.internal.Model.Statement;
import app.mizan.settlement.internal.StatementSettler.Finding;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * What happens when a statement's lines post (settlement.md 6.11, 7): the business event (full or the revision's
 * difference), the predecessor's lines and state SUPERSEDED, the statement's MATCHED and POSTED transitions, and the
 * exception drafts for disputes. Everything is written or enqueued in the caller's transaction.
 */
@Component
class SettlementPosting {

    static final String AUDIT_SUPERSEDED = "settlement.lines_superseded";

    private final BusinessEvents events;
    private final JobQueue jobs;
    private final JsonMapper json;
    private final SettlementStore store;
    private final AuditLog audit;
    private final OwnRiders ownRiders;

    SettlementPosting(BusinessEvents events, JobQueue jobs, JsonMapper json, SettlementStore store, AuditLog audit,
            OwnRiders ownRiders) {
        this.ownRiders = ownRiders;
        this.events = events;
        this.jobs = jobs;
        this.json = json;
        this.store = store;
        this.audit = audit;
    }

    /**
     * The statement date of the first revision of {@code statement}'s chain (following {@code supersedes}): the date
     * of the fee invoice that later revisions correct (fix M5). Bounded, so a broken chain cannot loop.
     */
    LocalDate firstIssueDate(Statement statement) {
        Statement first = statement;
        for (int i = 0; i < 100 && first.supersedesStatementId() != null; i++) {
            Statement previous = store.statement(first.supersedesStatementId()).orElse(null);
            if (previous == null) {
                break;
            }
            first = previous;
        }
        return first.statementDate();
    }

    /**
     * Posts a statement whose lines were just inserted POSTED (or moved HELD -> POSTED): submits the business event,
     * supersedes the predecessor and requests the statement's transitions to MATCHED and POSTED.
     *
     * @param full             the full RemittanceVerified of the statement
     * @param now              the same lines in the diff's terms
     * @param predecessor      the revision this one supersedes, null for a first issue
     * @param predecessorLines the predecessor's settlement lines (any status)
     * @param from             the statement's state now: PUBLISHED, or DOES_NOT_FOOT after a footing decision
     * @return the business event key
     */
    String post(Statement st, String providerCode, RemittanceVerified full, Posted now, Statement predecessor,
            List<PredecessorLine> predecessorLines, String from, String actorKind, String reason) {
        List<PredecessorLine> predecessorPosted = predecessorLines.stream()
                .filter(l -> "POSTED".equals(l.status())).toList();
        String eventKey;
        String eventType;
        if (predecessor != null && !predecessorPosted.isEmpty()) {
            List<Line> adjustments = store.lines(predecessor.id()).stream()
                    .filter(l -> l.role() != LineRole.PARCEL).toList();
            Posted before = EventAssembler.posted(predecessorPosted, adjustments);
            boolean banked = "BANKED".equals(predecessor.state()) || "CLOSED".equals(predecessor.state());
            StatementRevised revised = EventAssembler.revision(st, providerCode, predecessor.id(), banked, before, now,
                    firstIssueDate(predecessor));
            revised = releaseOverpaid(revised, store.overCredited(predecessor.id()));
            eventType = StatementRevised.EVENT_TYPE;
            eventKey = StatementRevised.eventKey(st.id());
            events.submit(new BusinessEventDraft(st.entityId(), eventType, eventKey, st.statementDate(), "settlement",
                    "statement", st.id(), revised));
        } else {
            eventType = RemittanceVerified.EVENT_TYPE;
            eventKey = RemittanceVerified.eventKey(st.id());
            full = ownRiders.target(st, full);
            events.submit(new BusinessEventDraft(st.entityId(), eventType, eventKey, st.statementDate(), "settlement",
                    "statement", st.id(), full));
        }
        if (predecessor != null) {
            int moved = predecessorLines.isEmpty() ? 0 : store.supersede(predecessor.id(), st.id());
            if (moved > 0) {
                audit.recordForEntity(st.entityId(), AUDIT_SUPERSEDED, "statement", predecessor.id().toString(),
                        predecessor.statementKey() + " r" + predecessor.revision() + ": " + moved
                                + " lines superseded by revision " + st.revision(),
                        Map.of("supersededBy", st.id().toString(), "revision", st.revision(), "lines", moved));
            }
            // from = the state the predecessor ends in: its own MATCHED/POSTED or DOES_NOT_FOOT requests may still be
            // queued, and intake retries a request whose from-state is still ahead (order-tolerant handler)
            String predecessorFrom = switch (predecessor.state()) {
                case "POSTED", "BANKED", "CLOSED", "DOES_NOT_FOOT", "SUPERSEDED" -> predecessor.state();
                default -> !predecessorPosted.isEmpty() ? "POSTED"
                        : !predecessorLines.isEmpty() ? "DOES_NOT_FOOT" : predecessor.state();
            };
            if (!"SUPERSEDED".equals(predecessorFrom)) {
                transition(predecessor.id(), predecessorFrom, "SUPERSEDED", actorKind,
                        "superseded by revision " + st.revision());
            }
        }
        transition(st.id(), from, "MATCHED", actorKind, reason);
        transition(st.id(), "MATCHED", "POSTED", actorKind, eventType);
        return eventKey;
    }

    /**
     * COD the superseded revision credited beyond what a parcel collected went to {@code OVERPAY:{statementKey}} (the
     * overflow of its Cash-at-courier item). When the revision lowers that COD, the correction releases the overpayment
     * first; debiting the closed parcel item instead would leave both items open against each other.
     *
     * @param overCredited per normalized AWB, the COD credited beyond the expected COD
     */
    static StatementRevised releaseOverpaid(StatementRevised revised, Map<String, Long> overCredited) {
        List<RemittanceVerified.Line> lines = new ArrayList<>();
        List<RemittanceVerified.Adjustment> adjustments = new ArrayList<>(revised.adjustments());
        for (RemittanceVerified.Line line : revised.lines()) {
            long released = Math.min(Math.max(0, -line.codMinor()), overCredited.getOrDefault(line.awb(), 0L));
            if (released > 0) {
                adjustments.add(new RemittanceVerified.Adjustment(RemittanceVerified.AdjustmentKind.OTHER, -released,
                        "COD-CORRECTION:" + line.awb(), OpenItemKeys.overpay(revised.statementKey())));
            }
            lines.add(released == 0 ? line : new RemittanceVerified.Line(line.awb(), line.shipmentId(),
                    line.codMinor() + released, line.fees()));
        }
        return new StatementRevised(revised.statementId(), revised.statementKey(), revised.supersedesStatementId(),
                revised.banked(), lines, revised.netDeltaMinor(), revised.providerPartyId(), revised.providerCode(),
                revised.statementDate(), adjustments, revised.currency(), revised.feeInvoiceDate());
    }

    /** Enqueues {@code intake.transition-statement}. */
    void transition(UUID statementId, String from, String to, String actorKind, String reason) {
        String text = reason == null ? null : reason.length() > 500 ? reason.substring(0, 500) : reason;
        jobs.enqueue(IntakeJobs.TRANSITION_STATEMENT, new TransitionStatement(statementId, StatementState.valueOf(from),
                StatementState.valueOf(to), actorKind, text));
    }

    /**
     * Enqueues {@code disputes.raise-exceptions} with one {@code ExceptionDraft} per finding (at most
     * {@link RaiseExceptions#MAX_DRAFTS} per job). The drafts are written as JSON in the record's shape: a duplicate
     * COD credit or a status conflict without variance has exposure 0, which the binding cross-lane decision allows.
     */
    void raise(Statement st, List<Finding> findings) {
        if (findings.isEmpty()) {
            return;
        }
        for (int start = 0; start < findings.size(); start += RaiseExceptions.MAX_DRAFTS) {
            ArrayNode drafts = json.createArrayNode();
            for (Finding f : findings.subList(start, Math.min(findings.size(), start + RaiseExceptions.MAX_DRAFTS))) {
                drafts.add(draft(st, f));
            }
            ObjectNode payload = json.createObjectNode();
            payload.set("drafts", drafts);
            jobs.enqueue(DisputesJobs.RAISE_EXCEPTIONS, payload);
        }
    }

    ObjectNode draft(Statement st, Finding f) {
        ObjectNode d = json.createObjectNode();
        d.put("entityId", st.entityId().toString());
        d.put("type", f.type().name());
        d.put("evidenceKey", f.evidenceKey());
        d.put("providerPartyId", st.counterpartyId().toString());
        d.put("shipmentId", f.shipmentId() == null ? null : f.shipmentId().toString());
        d.put("awb", f.awb());
        d.put("statementId", st.id().toString());
        ArrayNode ids = d.putArray("statementLineIds");
        f.statementLineIds().forEach(id -> ids.add(id.toString()));
        d.put("exposureMinor", f.exposureMinor());
        d.put("currency", st.currency());
        d.put("triggerDate", st.statementDate().toString());
        ObjectNode evidence = json.valueToTree(f.evidence());
        evidence.put("statementKey", st.statementKey());
        evidence.put("statementRef", st.statementRef());
        d.set("evidence", evidence);
        return d;
    }
}
