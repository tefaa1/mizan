package app.mizan.payables.web;

import app.mizan.payables.internal.PayablesCommands;
import app.mizan.payables.internal.PayablesQueries;
import app.mizan.platform.entity.EntityContext;
import app.mizan.platform.entity.EntityMode;
import app.mizan.platform.entity.RequiresMode;
import app.mizan.platform.security.CurrentUser;
import app.mizan.platform.security.Permission;
import app.mizan.platform.web.DomainException;
import app.mizan.platform.web.Idempotent;
import app.mizan.platform.web.PageResponse;
import app.mizan.platform.web.Problems;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.LocalDate;
import java.util.Set;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpHeaders;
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
 * Payments, advances, cash and reports (r2a 6.5 B9-B13). Books mode only.
 */
@RestController
@RequiresMode(EntityMode.BOOKS)
@Tag(name = "Payables", description = "Bills, expense claims, payment runs and payments")
public class PaymentsController {

    private final EntityContext entity;
    private final PayablesQueries queries;
    private final PayablesCommands commands;
    private final CurrentUser user;

    public PaymentsController(EntityContext entity, PayablesQueries queries, PayablesCommands commands,
            CurrentUser user) {
        this.entity = entity;
        this.queries = queries;
        this.commands = commands;
        this.user = user;
    }

    @GetMapping("/api/payments")
    @PreAuthorize("hasAuthority('payables:read')")
    @Operation(summary = "List payments", description = "Newest first.")
    public PageResponse<PaymentSummary> list(
            @RequestParam(name = "kind", required = false) String kind,
            @RequestParam(name = "state", required = false) String state,
            @RequestParam(name = "partyId", required = false) UUID partyId,
            @RequestParam(name = "runId", required = false) UUID runId,
            @RequestParam(name = "page", required = false) Integer page,
            @RequestParam(name = "size", required = false) Integer size) {
        return queries.payments(entity.requireEntityId(), kind, state, partyId, runId, page, size);
    }

    @GetMapping("/api/payments/{id}")
    @PreAuthorize("hasAuthority('payables:read')")
    @Operation(summary = "Read a payment", description = "With its allocations; ETag = version.")
    public ResponseEntity<PaymentDetail> get(
            @PathVariable("id") UUID id) {
        return withEtag(HttpStatus.OK, queries.payment(entity.requireEntityId(), id));
    }

    @PostMapping("/api/payments")
    @PreAuthorize("hasAuthority('payments:manage')")
    @Idempotent
    @Operation(summary = "Request a payment outside bills (ADVANCE, PREPAYMENT, TAX)",
            description = "201 REQUESTED with its approval; TAX needs allocations[0].openItemKey of an open "
                    + "SI:/SALTAX:/TAX:/WHT: item (422 amount_exceeds_open_item). Idempotency-Key required.")
    public ResponseEntity<PaymentDetail> create(
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestBody PaymentRequest request) {
        UUID entityId = entity.requireEntityId();
        UUID id = commands.requestPayment(entityId, request);
        return withEtag(HttpStatus.CREATED, queries.payment(entityId, id));
    }

    @PostMapping("/api/payments/{id}/events")
    @PreAuthorize("hasAnyAuthority('payments:manage', 'cash:manage')")
    @Operation(summary = "Record a payment event",
            description = "PAID_CASH and REMAINDER_RETURNED need cash:manage; PRESENTED, BOUNCED, FAILED, CANCELLED "
                    + "need payments:manage. If-Match required.")
    public ResponseEntity<PaymentDetail> event(
            @PathVariable("id") UUID id,
            @RequestHeader(name = "If-Match", required = false) String ifMatch,
            @RequestBody PaymentEventRequest request) {
        UUID entityId = entity.requireEntityId();
        queries.payment(entityId, id);
        Permission needed = Set.of("PAID_CASH", "REMAINDER_RETURNED").contains(request.type())
                ? Permission.CASH_MANAGE : Permission.PAYMENTS_MANAGE;
        if (!user.has(needed)) {
            throw DomainException.forbidden("forbidden", "This event needs " + needed.wire() + ".");
        }
        commands.paymentEvent(id, ifMatch, request);
        return withEtag(HttpStatus.OK, queries.payment(entityId, id));
    }

    @GetMapping("/api/payables/reports/{report}")
    @PreAuthorize("hasAuthority('payables:read')")
    @Operation(summary = "Payables reports", description = "ap-aging (asOf), advances-and-cash (asOf), withholding "
            + "(from, to); 404 for another report.")
    public PayablesReport report(
            @PathVariable("report") String report,
            @RequestParam(name = "asOf", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf,
            @RequestParam(name = "periodId", required = false) UUID periodId,
            @RequestParam(name = "from", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(name = "to", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return queries.report(entity.requireEntityId(), report, asOf, from, to);
    }

    static ResponseEntity<PaymentDetail> withEtag(HttpStatus status, PaymentDetail body) {
        return ResponseEntity.status(status).header(HttpHeaders.ETAG, Problems.etag(body.version())).body(body);
    }
}
