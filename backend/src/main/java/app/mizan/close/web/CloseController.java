package app.mizan.close.web;

import app.mizan.close.internal.CloseService;
import app.mizan.close.internal.Procedures;
import app.mizan.close.internal.RecurringJournals;
import app.mizan.platform.approvals.ApprovalRef;
import app.mizan.platform.entity.EntityContext;
import app.mizan.platform.security.CurrentUser;
import app.mizan.platform.security.Permission;
import app.mizan.platform.web.DomainException;
import app.mizan.platform.web.PageResponse;
import app.mizan.platform.web.Problems;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.net.URI;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The month-end close (r2b 6.4 C1-C7).
 */
@RestController
@Tag(name = "Close", description = "Month-end close checklist, procedures and recurring journals")
public class CloseController {

    private final CloseService close;
    private final Procedures procedures;
    private final RecurringJournals recurring;
    private final EntityContext entities;
    private final CurrentUser user;

    CloseController(CloseService close, Procedures procedures, RecurringJournals recurring, EntityContext entities,
            CurrentUser user) {
        this.close = close;
        this.procedures = procedures;
        this.recurring = recurring;
        this.entities = entities;
        this.user = user;
    }

    @GetMapping("/api/periods/{periodId}/checklist")
    @PreAuthorize("hasAuthority('close:read')")
    @Operation(summary = "The close checklist of a period (generated from the template on first read; ETag = period version)")
    public ResponseEntity<CloseChecklist> checklist(
            @PathVariable("periodId") UUID periodId) {
        CloseChecklist checklist = close.checklist(entities.requireEntityId(), periodId);
        return ResponseEntity.ok().eTag(Problems.etag(checklist.period().version())).body(checklist);
    }

    @PostMapping("/api/periods/{periodId}/procedures/{procedure}")
    @PreAuthorize("hasAuthority('close:prepare')")
    @Operation(summary = "Run a close procedure (CHECKS, ACCRUALS, FX_REVALUATION, INVENTORY_TRUE_UP)")
    public ProcedureResult procedure(
            @PathVariable("periodId") UUID periodId,
            @PathVariable("procedure") String procedure,
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestBody(required = false) ProcedureRequest request) {
        return procedures.run(entities.requireEntityId(), periodId, procedure,
                request == null ? null : request.snapshotStatementId(), user.userId());
    }

    @PostMapping("/api/close-tasks/{taskId}/transitions")
    @PreAuthorize("hasAuthority('close:prepare')")
    @Operation(summary = "Move a close task; WAIVED answers 202 with the CLOSE_WAIVER request")
    public ResponseEntity<Object> taskTransition(
            @PathVariable("taskId") UUID taskId,
            @RequestHeader(name = "If-Match", required = false) String ifMatch,
            @RequestBody CloseTaskTransitionRequest request) {
        int version = Problems.ifMatchVersion(ifMatch);
        Object result = close.transitionTask(entities.requireEntityId(), taskId, version, request.to(),
                request.reason(), user.userId());
        if (result instanceof ApprovalRef ref) {
            return ResponseEntity.status(HttpStatus.ACCEPTED).body(new ApprovalAccepted(ref.requestId()));
        }
        CloseTaskDto task = (CloseTaskDto) result;
        return ResponseEntity.ok().eTag(Problems.etag(task.version())).body(task);
    }

    @PostMapping("/api/periods/{periodId}/transitions")
    @PreAuthorize("hasAnyAuthority('close:close', 'periods:reopen')")
    @Operation(summary = "Soft-close, close or reopen a period (REOPENED answers 202 with the PERIOD_REOPEN request)")
    public ResponseEntity<PeriodTransition> periodTransition(
            @PathVariable("periodId") UUID periodId,
            @RequestHeader(name = "If-Match", required = false) String ifMatch,
            @RequestBody PeriodTransitionRequest request) {
        int version = Problems.ifMatchVersion(ifMatch);
        boolean reopen = "REOPENED".equals(request.to());
        if (!user.has(reopen ? Permission.PERIODS_REOPEN : Permission.CLOSE_CLOSE)) {
            throw DomainException.forbidden("forbidden", "You may not make this period transition.");
        }
        PeriodTransition result = close.transitionPeriod(entities.requireEntityId(), periodId, version,
                request.to(), request.reason(), user.userId());
        return ResponseEntity.status(reopen ? HttpStatus.ACCEPTED : HttpStatus.OK)
                .eTag(Problems.etag(result.version())).body(result);
    }

    @GetMapping("/api/recurring-journals")
    @PreAuthorize("hasAuthority('close:read')")
    @Operation(summary = "List recurring journals")
    public PageResponse<RecurringJournalDto> recurringJournals(
            @RequestParam(name = "state", required = false) String state,
            @RequestParam(name = "page", required = false) Integer page,
            @RequestParam(name = "size", required = false) Integer size) {
        int p = page == null ? 0 : Math.max(page, 0);
        int s = size == null ? 50 : Math.min(Math.max(size, 1), 200);
        return recurring.list(entities.requireEntityId(), state, p, s);
    }

    @PostMapping("/api/recurring-journals")
    @PreAuthorize("hasAuthority('journals:create')")
    @Operation(summary = "Create a recurring journal (or its next revision)")
    public ResponseEntity<RecurringJournalDto> createRecurringJournal(
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestBody RecurringJournalRequest request) {
        RecurringJournalDto dto = recurring.create(entities.requireEntityId(), request, user.userId());
        return ResponseEntity.created(URI.create("/api/recurring-journals/" + dto.id()))
                .eTag(Problems.etag(dto.version())).body(dto);
    }

    @PostMapping("/api/recurring-journals/{id}/transitions")
    @PreAuthorize("hasAuthority('journals:approve')")
    @Operation(summary = "Activate or retire a recurring journal")
    public ResponseEntity<RecurringJournalDto> recurringJournalTransition(
            @PathVariable("id") UUID id,
            @RequestHeader(name = "If-Match", required = false) String ifMatch,
            @RequestBody RecurringJournalTransitionRequest request) {
        RecurringJournalDto dto = recurring.transition(entities.requireEntityId(), id, Problems.ifMatchVersion(ifMatch),
                request.to(), request.effectiveTo(), user.userId());
        return ResponseEntity.ok().eTag(Problems.etag(dto.version())).body(dto);
    }
}
