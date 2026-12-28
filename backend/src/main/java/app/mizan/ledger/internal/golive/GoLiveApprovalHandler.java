package app.mizan.ledger.internal.golive;

import app.mizan.ledger.BusinessEventDraft;
import app.mizan.ledger.BusinessEventTypes;
import app.mizan.ledger.BusinessEvents;
import app.mizan.ledger.GoLiveApproved;
import app.mizan.platform.approvals.ApprovalDecision;
import app.mizan.platform.approvals.ApprovalRequestView;
import app.mizan.platform.approvals.ApprovalSubjectHandler;
import app.mizan.platform.approvals.ApprovalSubjectTypes;
import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.entity.GoLiveState;
import app.mizan.platform.entity.LegalEntities;
import app.mizan.platform.entity.LegalEntity;
import app.mizan.platform.security.Permission;
import app.mizan.platform.web.DomainException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * Decides GO_LIVE approval requests (docs/spec/ledger.md 11.5): approval moves the entity TIED_OUT -> APPROVED and
 * submits the GoLiveApproved event with the frozen lines; the posting worker then posts the opening journal.
 */
@Component
class GoLiveApprovalHandler implements ApprovalSubjectHandler {

    private final LegalEntities entities;
    private final BusinessEvents events;
    private final GoLiveService goLive;
    private final AuditLog audit;

    GoLiveApprovalHandler(LegalEntities entities, BusinessEvents events, GoLiveService goLive, AuditLog audit) {
        this.entities = entities;
        this.events = events;
        this.goLive = goLive;
        this.audit = audit;
    }

    @Override
    public String subjectType() {
        return ApprovalSubjectTypes.GO_LIVE;
    }

    @Override
    public Permission defaultPermission() {
        return Permission.GOLIVE_APPROVE;
    }

    @Override
    public void beforeDecision(ApprovalRequestView request, UUID deciderId, ApprovalDecision decision) {
        LegalEntity entity = entity(request.subjectId());
        if (entity.goLiveState() != GoLiveState.TIED_OUT) {
            throw GoLiveService.stateConflict(entity.goLiveState(),
                    "The go-live is " + entity.goLiveState() + ", not TIED_OUT.");
        }
        Set<String> current = new HashSet<>();
        goLive.fileFingerprint(entity.id())
                .forEach(f -> current.add(f.get("statementId") + "|" + f.get("revision")));
        Set<String> frozen = new HashSet<>();
        for (JsonNode f : request.payload().path("files")) {
            frozen.add(f.path("statementId").asString() + "|" + f.path("revision").asInt());
        }
        if (!current.equals(frozen)) {
            throw new DomainException("golive_files_changed",
                    "The go-live files changed after the submission; run the tie-outs and submit again.",
                    HttpStatus.CONFLICT);
        }
    }

    @Override
    public void onApproved(ApprovalRequestView request, UUID finalApproverId) {
        LegalEntity entity = entity(request.subjectId());
        entities.setGoLiveState(entity.id(), GoLiveState.TIED_OUT, GoLiveState.APPROVED);
        GoLiveApproved approved = new GoLiveApproved(entity.id(), entity.cutOverDate(), lines(request.payload()));
        LocalDate documentDate = entity.openingPeriodEnd() != null ? entity.openingPeriodEnd()
                : entity.cutOverDate().minusDays(1);
        UUID eventId = events.submit(new BusinessEventDraft(entity.id(), BusinessEventTypes.GO_LIVE_APPROVED,
                BusinessEventTypes.GO_LIVE_APPROVED + ":" + entity.id(), documentDate, "ledger", "legal_entity",
                entity.id(), approved));
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("approvalRequestId", request.id().toString());
        data.put("businessEventId", eventId.toString());
        data.put("lineCount", approved.lines().size());
        audit.recordForEntity(entity.id(), "ledger.golive_approved", "legal_entity", entity.id().toString(),
                "Go-live approved; the opening journal will post", data);
    }

    @Override
    public void onRejected(ApprovalRequestView request, UUID deciderId, String reason) {
        audit.recordForEntity(request.subjectId(), "ledger.golive_rejected", "legal_entity",
                request.subjectId().toString(), "Go-live rejected",
                Map.of("approvalRequestId", request.id().toString(), "reason", reason == null ? "" : reason));
    }

    static List<GoLiveApproved.Line> lines(JsonNode payload) {
        List<GoLiveApproved.Line> lines = new ArrayList<>();
        for (JsonNode l : payload.path("lines")) {
            lines.add(new GoLiveApproved.Line(l.path("accountCode").asString(), text(l, "openItemKey"),
                    text(l, "partyId") == null ? null : UUID.fromString(text(l, "partyId")),
                    l.path("amountMinor").longValue(), text(l, "reference"),
                    text(l, "openedOn") == null ? null : LocalDate.parse(text(l, "openedOn"))));
        }
        return lines;
    }

    private static String text(JsonNode node, String member) {
        JsonNode v = node.get(member);
        return v == null || v.isNull() ? null : v.asString();
    }

    private LegalEntity entity(UUID id) {
        return entities.find(id).orElseThrow(() -> DomainException.notFound("legal_entity", id));
    }
}
