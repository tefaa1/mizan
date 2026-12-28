package app.mizan.payables.web;

import app.mizan.payables.internal.PayablesCommands;
import app.mizan.payables.internal.PayablesQueries;
import app.mizan.platform.entity.EntityContext;
import app.mizan.platform.entity.EntityMode;
import app.mizan.platform.entity.RequiresMode;
import app.mizan.platform.web.PageResponse;
import app.mizan.platform.web.Problems;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Payment runs (r2a 6.5 B5-B8, 5.2, 5.3). Books mode only.
 */
@RestController
@RequiresMode(EntityMode.BOOKS)
@Tag(name = "Payables", description = "Bills, expense claims, payment runs and payments")
public class PaymentRunsController {

    private final EntityContext entity;
    private final PayablesQueries queries;
    private final PayablesCommands commands;

    public PaymentRunsController(EntityContext entity, PayablesQueries queries, PayablesCommands commands) {
        this.entity = entity;
        this.queries = queries;
        this.commands = commands;
    }

    @GetMapping("/api/payment-runs")
    @PreAuthorize("hasAuthority('payables:read')")
    @Operation(summary = "List payment runs", description = "Newest first.")
    public PageResponse<PaymentRunSummary> list(
            @RequestParam(name = "state", required = false) String state,
            @RequestParam(name = "page", required = false) Integer page,
            @RequestParam(name = "size", required = false) Integer size) {
        return queries.runs(entity.requireEntityId(), state, page, size);
    }

    @GetMapping("/api/payment-runs/{id}")
    @PreAuthorize("hasAuthority('payables:read')")
    @Operation(summary = "Read a payment run", description = "Payments, skipped and deferred items, files.")
    public ResponseEntity<PaymentRunDetail> get(
            @PathVariable("id") UUID id) {
        return withEtag(HttpStatus.OK, queries.run(entity.requireEntityId(), id));
    }

    @PutMapping("/api/payment-runs/{id}")
    @PreAuthorize("hasAuthority('runs:prepare')")
    @Operation(summary = "Propose (If-None-Match: *) or adjust (If-Match) a payment run",
            description = "Create applies the proposal rules (r2a 5.2) and answers 201 DRAFT; 422 "
                    + "money_account_not_bank. Update (DRAFT only) excludes payments or bills.")
    public ResponseEntity<PaymentRunDetail> upsert(
            @PathVariable("id") UUID id,
            @RequestHeader(name = "If-Match", required = false) String ifMatch,
            @RequestHeader(name = "If-None-Match", required = false) String ifNoneMatch,
            @RequestBody PaymentRunUpsertRequest request) {
        UUID entityId = entity.requireEntityId();
        boolean create = "*".equals(ifNoneMatch == null ? null : ifNoneMatch.strip());
        if (!create) {
            queries.run(entityId, id);
        }
        commands.upsertRun(entityId, id, create, ifMatch, request);
        return withEtag(create ? HttpStatus.CREATED : HttpStatus.OK, queries.run(entityId, id));
    }

    @PostMapping("/api/payment-runs/{id}/transitions")
    @PreAuthorize("hasAnyAuthority('runs:prepare', 'payments:release')")
    @Operation(summary = "Submit, generate the file, release or cancel a payment run",
            description = "SUBMITTED (runs:prepare); FILE_GENERATED (payments:release, version n+1); RELEASED "
                    + "(payments:release, fileSha256, step-up; 409 segregation_of_duties, 409 file_changed); "
                    + "CANCELLED (reason). If-Match required.")
    public ResponseEntity<PaymentRunDetail> transition(
            @PathVariable("id") UUID id,
            @RequestHeader(name = "If-Match", required = false) String ifMatch,
            @RequestBody PaymentRunTransitionRequest request) {
        UUID entityId = entity.requireEntityId();
        queries.run(entityId, id);
        commands.runTransition(id, ifMatch, request);
        return withEtag(HttpStatus.OK, queries.run(entityId, id));
    }

    static ResponseEntity<PaymentRunDetail> withEtag(HttpStatus status, PaymentRunDetail body) {
        return ResponseEntity.status(status).header(HttpHeaders.ETAG, Problems.etag(body.version())).body(body);
    }
}
