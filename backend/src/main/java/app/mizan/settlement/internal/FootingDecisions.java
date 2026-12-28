package app.mizan.settlement.internal;

import app.mizan.platform.audit.Actor;
import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.security.CurrentUser;
import app.mizan.platform.time.AppClock;
import app.mizan.platform.web.DomainException;
import app.mizan.settlement.LineRole;
import app.mizan.settlement.internal.EventAssembler.Posted;
import app.mizan.settlement.internal.Model.Line;
import app.mizan.settlement.internal.Model.PredecessorLine;
import app.mizan.settlement.internal.Model.Statement;
import app.mizan.settlement.web.FootingDecision;
import app.mizan.settlement.web.FootingDecisionResponse;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * {@code POST /api/statements/{id}/footing-decision} (settlement.md 7): a finance manager who did not upload the file
 * accepts the verified lines of a statement that does not foot (HELD -> POSTED, the business event, DOES_NOT_FOOT ->
 * MATCHED -> POSTED), or keeps it held for the courier's re-issue.
 */
@Service
public class FootingDecisions {

    static final String AUDIT_DECIDED = "settlement.footing_decided";

    private final SettlementStore store;
    private final SettlementPosting posting;
    private final AuditLog audit;
    private final CurrentUser currentUser;
    private final AppClock clock;

    FootingDecisions(SettlementStore store, SettlementPosting posting, AuditLog audit, CurrentUser currentUser,
            AppClock clock) {
        this.store = store;
        this.posting = posting;
        this.audit = audit;
        this.currentUser = currentUser;
        this.clock = clock;
    }

    @Transactional
    public FootingDecisionResponse decide(UUID entityId, UUID statementId, FootingDecision decision, String reason) {
        Statement st = store.statement(statementId)
                .filter(s -> s.entityId().equals(entityId))
                .filter(s -> "REMITTANCE".equals(s.kind()) || "WALLET".equals(s.kind()))
                .orElseThrow(() -> DomainException.notFound("Remittance statement", statementId));
        store.lockProvider(st.entityId(), st.counterpartyId());
        List<PredecessorLine> lines = store.settledLines(st.id());
        boolean held = lines.stream().anyMatch(l -> "HELD".equals(l.status()));
        if (!"DOES_NOT_FOOT".equals(st.state()) || !held) {
            throw new DomainException("statement_not_held",
                    "Only a statement that does not foot and still holds its lines takes a footing decision.",
                    HttpStatus.CONFLICT, Map.of("state", st.state()));
        }
        UUID decider = currentUser.userId();
        if (store.uploadedBy(st.importFileId()).map(decider::equals).orElse(false)) {
            throw new DomainException("segregation_of_duties",
                    "The person who uploaded the statement cannot decide on its footing.", HttpStatus.CONFLICT,
                    Map.of("rule", "footing_by_uploader"));
        }
        long computed = lines.stream().mapToLong(PredecessorLine::netMinor).sum();
        int posted = 0;
        String newState = st.state();
        if (decision == FootingDecision.ACCEPT_LINES) {
            String providerCode = store.partyCode(st.counterpartyId()).orElse("UNKNOWN");
            List<Line> adjustments = store.lines(st.id()).stream().filter(l -> l.role() != LineRole.PARCEL).toList();
            posted = store.post(st.id());
            List<PredecessorLine> nowPosted = store.settledLines(st.id());
            Posted now = EventAssembler.posted(nowPosted, adjustments);
            Statement predecessor = st.supersedesStatementId() == null ? null
                    : store.statement(st.supersedesStatementId()).orElse(null);
            List<PredecessorLine> predecessorLines = predecessor == null ? List.of()
                    : store.settledLines(predecessor.id());
            posting.post(st, providerCode, EventAssembler.remittance(st, providerCode, now), now, predecessor,
                    predecessorLines, "DOES_NOT_FOOT", Actor.HUMAN, reason);
            newState = "POSTED";
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("decision", decision.name());
        data.put("reason", reason);
        data.put("declared", st.declaredNetMinor());
        data.put("computed", computed);
        data.put("postedLines", posted);
        audit.recordForEntity(st.entityId(), AUDIT_DECIDED, "statement", st.id().toString(),
                st.statementKey() + " r" + st.revision() + ": " + decision + " (" + reason + ")", data);
        return new FootingDecisionResponse(st.id(), decision, newState, posted, decider, clock.instant());
    }
}
