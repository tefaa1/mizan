package app.mizan.ledger.internal.golive;

import app.mizan.ledger.GoLiveApproved;
import app.mizan.ledger.web.GoLiveSubmissionDto;
import app.mizan.ledger.web.TieOutCheckDto;
import app.mizan.ledger.web.TieOutReportDto;
import app.mizan.ledger.web.TieOutRunDto;
import app.mizan.platform.approvals.ApprovalRef;
import app.mizan.platform.approvals.ApprovalRequestView;
import app.mizan.platform.approvals.ApprovalSubjectTypes;
import app.mizan.platform.approvals.Approvals;
import app.mizan.platform.approvals.OpenApproval;
import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.entity.GoLiveState;
import app.mizan.platform.entity.LegalEntities;
import app.mizan.platform.entity.LegalEntity;
import app.mizan.platform.money.Money;
import app.mizan.platform.security.CurrentUser;
import app.mizan.platform.time.AppClock;
import app.mizan.platform.web.DomainException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** Go-live commands (docs/spec/ledger.md 11.3, 11.4): run the tie-outs, submit for approval. */
@Service
public class GoLiveService {

    private final GoLiveReader reader;
    private final LegalEntities entities;
    private final Approvals approvals;
    private final CurrentUser currentUser;
    private final AuditLog audit;
    private final AppClock clock;
    private final JsonMapper json;

    GoLiveService(GoLiveReader reader, LegalEntities entities, Approvals approvals, CurrentUser currentUser,
            AuditLog audit, AppClock clock, JsonMapper json) {
        this.reader = reader;
        this.entities = entities;
        this.approvals = approvals;
        this.currentUser = currentUser;
        this.audit = audit;
        this.clock = clock;
        this.json = json;
    }

    /** The tie-outs computed now, without any state change. */
    @Transactional(readOnly = true)
    public TieOutReportDto report(UUID entityId) {
        return report(reader.read(entity(entityId)));
    }

    TieOutReportDto report(GoLiveData data) {
        List<TieOutCheckDto> checks = TieOuts.run(data);
        return new TieOutReportDto(TieOuts.passed(checks), clock.instant(), checks);
    }

    /** {@code POST /api/go-live/tie-outs}. */
    @Transactional
    public TieOutRunDto runTieOuts(UUID entityId) {
        LegalEntity entity = entity(entityId);
        GoLiveState state = entity.goLiveState();
        if (state != GoLiveState.IMPORTED && state != GoLiveState.TIED_OUT) {
            throw stateConflict(state, "The tie-outs run only while the go-live is IMPORTED or TIED_OUT.");
        }
        TieOutReportDto report = report(reader.read(entity));
        GoLiveState next = state;
        if (report.passed() && state == GoLiveState.IMPORTED) {
            next = entities.setGoLiveState(entityId, GoLiveState.IMPORTED, GoLiveState.TIED_OUT).goLiveState();
        } else if (!report.passed() && state == GoLiveState.TIED_OUT) {
            cancelPending(entityId, "go-live tie-outs failed");
            next = entities.setGoLiveState(entityId, GoLiveState.TIED_OUT, GoLiveState.IMPORTED).goLiveState();
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("passed", report.passed());
        data.put("failedChecks", report.checks().stream().filter(c -> !c.passed() && c.blocking())
                .map(TieOutCheckDto::checkId).toList());
        data.put("state", next.name());
        audit.recordForEntity(entityId, "ledger.golive_tieouts_run", "legal_entity", entityId.toString(),
                report.passed() ? "Go-live tie-outs passed" : "Go-live tie-outs failed", data);
        return new TieOutRunDto(next, report);
    }

    /** {@code POST /api/go-live/submit}. */
    @Transactional(noRollbackFor = TieOutsFailed.class)
    public GoLiveSubmissionDto submit(UUID entityId, String note) {
        LegalEntity entity = entity(entityId);
        if (entity.goLiveState() != GoLiveState.TIED_OUT) {
            throw stateConflict(entity.goLiveState(), "Submit needs the go-live TIED_OUT; run the tie-outs first.");
        }
        if (approvals.findPending(ApprovalSubjectTypes.GO_LIVE, entityId).isPresent()) {
            throw new DomainException("approval_pending", "A go-live approval request is already pending.",
                    HttpStatus.CONFLICT);
        }
        GoLiveData data = reader.read(entity);
        TieOutReportDto report = report(data);
        List<GoLiveApproved.Line> lines = TieOuts.freeze(data);
        long sum = lines.stream().mapToLong(GoLiveApproved.Line::amountMinor).sum();
        if (!report.passed() || lines.isEmpty() || sum != 0) {
            entities.setGoLiveState(entityId, GoLiveState.TIED_OUT, GoLiveState.IMPORTED);
            audit.recordForEntity(entityId, "ledger.golive_tieouts_run", "legal_entity", entityId.toString(),
                    "Go-live tie-outs failed on submit", Map.of("passed", false, "state", "IMPORTED"));
            throw new TieOutsFailed(sum != 0 ? "The opening lines do not balance (" + sum + ")."
                    : "The go-live tie-outs no longer pass; the go-live is back to IMPORTED.");
        }
        long debit = lines.stream().mapToLong(l -> Math.max(l.amountMinor(), 0)).sum();
        long credit = lines.stream().mapToLong(l -> Math.max(-l.amountMinor(), 0)).sum();
        ObjectNode payload = json.createObjectNode();
        payload.put("cutOverDate", String.valueOf(entity.cutOverDate()));
        payload.put("openingPeriodEnd", String.valueOf(entity.openingPeriodEnd()));
        if (note == null || note.isBlank()) {
            payload.putNull("note");
        } else {
            payload.put("note", note.strip());
        }
        ArrayNode files = payload.putArray("files");
        for (GoLiveData.File f : data.files()) {
            files.addObject().put("statementId", f.statementId().toString()).put("kind", f.kind())
                    .put("revision", f.revision());
        }
        payload.putObject("totals").put("debitMinor", debit).put("creditMinor", credit)
                .put("itemCount", lines.stream().filter(l -> l.openItemKey() != null).count());
        payload.set("lines", json.valueToTree(lines));
        String summary = "Opening balances of " + entity.code() + " at cut-over " + entity.cutOverDate() + ": "
                + lines.size() + " lines";
        ApprovalRef ref = approvals.open(new OpenApproval(entityId, ApprovalSubjectTypes.GO_LIVE, entityId,
                currentUser.userId(), Money.of(debit, entity.functionalCurrency()), summary, payload));
        Map<String, Object> audited = new LinkedHashMap<>();
        audited.put("approvalRequestId", ref.requestId().toString());
        audited.put("lineCount", lines.size());
        audited.put("debitMinor", debit);
        audit.recordForEntity(entityId, "ledger.golive_submitted", "legal_entity", entityId.toString(), summary,
                audited);
        GoLiveState now = entity(entityId).goLiveState();
        return new GoLiveSubmissionDto(ref.requestId(), ref.state().name(), now);
    }

    /** Cancels a pending GO_LIVE request of the entity, if any. */
    void cancelPending(UUID entityId, String reason) {
        Optional<ApprovalRequestView> pending = approvals.findPending(ApprovalSubjectTypes.GO_LIVE, entityId);
        pending.ifPresent(p -> approvals.cancel(p.id(), reason));
    }

    /** True when an OPENING_TB and at least one OPENING_ITEMS statement are published. */
    boolean hasAllFiles(UUID entityId) {
        List<GoLiveData.File> files = reader.files(entityId);
        return files.stream().anyMatch(f -> "OPENING_TB".equals(f.kind()))
                && files.stream().anyMatch(f -> "OPENING_ITEMS".equals(f.kind()));
    }

    /** The statement ids, kinds and revisions of the latest go-live files (compared with a request's payload). */
    List<Map<String, Object>> fileFingerprint(UUID entityId) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (GoLiveData.File f : reader.files(entityId)) {
            out.add(Map.of("statementId", f.statementId().toString(), "kind", f.kind(), "revision", f.revision()));
        }
        return out;
    }

    private LegalEntity entity(UUID entityId) {
        return entities.find(entityId).orElseThrow(() -> DomainException.notFound("legal_entity", entityId));
    }

    static DomainException stateConflict(GoLiveState state, String message) {
        return new DomainException("golive_state", message, HttpStatus.CONFLICT,
                Map.of("currentState", state.name()));
    }

    /** 409 {@code tie_outs_failed}; the state change back to IMPORTED commits. */
    static final class TieOutsFailed extends DomainException {

        TieOutsFailed(String message) {
            super("tie_outs_failed", message, HttpStatus.CONFLICT);
        }
    }
}
