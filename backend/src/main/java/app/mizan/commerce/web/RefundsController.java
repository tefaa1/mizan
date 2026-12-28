package app.mizan.commerce.web;

import app.mizan.commerce.refunds.RefundService;
import app.mizan.platform.entity.EntityContext;
import app.mizan.platform.security.CurrentUser;
import app.mizan.platform.web.DomainException;
import app.mizan.platform.web.PageResponse;
import app.mizan.platform.web.Problems;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.net.URI;
import java.util.List;
import java.util.UUID;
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
 * Customer refunds (r2a 6.6 C1-C3). Payee details leave the server as the last 4 characters only.
 */
@RestController
@Tag(name = "Commerce", description = "Orders, shipments and products synced from the store and the couriers")
public class RefundsController {

    private final RefundService refunds;
    private final EntityContext entity;
    private final CurrentUser user;

    RefundsController(RefundService refunds, EntityContext entity, CurrentUser user) {
        this.refunds = refunds;
        this.entity = entity;
        this.user = user;
    }

    @GetMapping("/api/refunds")
    @PreAuthorize("hasAuthority('commerce:read')")
    @Operation(summary = "List customer refunds (newest first); ?id= answers a page with that one refund",
            description = "Filters state and orderId. 404 refund_not_found for an unknown id.")
    public PageResponse<RefundDto> list(
            @RequestParam(name = "id", required = false) UUID id,
            @RequestParam(name = "state", required = false) String state,
            @RequestParam(name = "orderId", required = false) UUID orderId,
            @RequestParam(name = "page", required = false) Integer page,
            @RequestParam(name = "size", required = false) Integer size) {
        UUID entityId = entity.requireEntityId();
        if (id != null) {
            RefundDto one = refunds.find(entityId, id).orElseThrow(() -> DomainException.notFound("refund", id));
            return PageResponse.of(List.of(one), 0, 1, 1);
        }
        int p = page == null ? 0 : Math.max(0, page);
        int s = size == null ? 50 : Math.min(200, Math.max(1, size));
        return refunds.list(entityId, state, orderId, p, s);
    }

    @PutMapping("/api/refunds/{id}")
    @PreAuthorize("hasAuthority('refunds:request')")
    @Operation(summary = "Create (If-None-Match: *) or update a REQUESTED refund",
            description = "Create answers 201 REQUESTED (422 order_not_delivered, use_return_pickup, "
                    + "quantity_exceeds_delivered, returned_on_required, refund_empty; 412 refund_exists). Update "
                    + "needs If-Match (412 stale_version, 409 refund_not_requested). Payee details are encrypted.")
    public ResponseEntity<RefundDto> upsert(
            @PathVariable("id") UUID id,
            @RequestHeader(name = "If-Match", required = false) String ifMatch,
            @RequestHeader(name = "If-None-Match", required = false) String ifNoneMatch,
            @RequestBody RefundUpsertRequest request) {
        UUID entityId = entity.requireEntityId();
        if (ifMatch == null && "*".equals(ifNoneMatch == null ? null : ifNoneMatch.strip())) {
            RefundDto created = refunds.create(entityId, id, request, user.userId(), RefundService.SOURCE_FINANCE,
                    null, null);
            return ResponseEntity.status(HttpStatus.CREATED).location(URI.create("/api/refunds?id=" + id))
                    .eTag(Problems.etag(created.version())).body(created);
        }
        RefundDto updated = refunds.update(entityId, id, Problems.ifMatchVersion(ifMatch), request, user.userId());
        return ResponseEntity.ok().eTag(Problems.etag(updated.version())).body(updated);
    }

    @PostMapping("/api/refunds/{id}/transitions")
    @PreAuthorize("hasAuthority('refunds:request')")
    @Operation(summary = "Submit a refund for approval or cancel it",
            description = "to SUBMITTED opens the REFUND approval (422 method_required, payee_required, "
                    + "gateway_required); to CANCELLED cancels a REQUESTED refund or an APPROVED one without a sent "
                    + "payment (409 refund_payment_sent). If-Match required.")
    public ResponseEntity<RefundDto> transition(
            @PathVariable("id") UUID id,
            @RequestHeader(name = "If-Match", required = false) String ifMatch,
            @RequestBody RefundTransitionRequest request) {
        RefundDto moved = refunds.transition(entity.requireEntityId(), id, Problems.ifMatchVersion(ifMatch),
                request.to(), request.reason(), user.userId());
        return ResponseEntity.ok().eTag(Problems.etag(moved.version())).body(moved);
    }
}
