package app.mizan.platform.approvals;

import app.mizan.platform.security.CurrentUser;
import app.mizan.platform.web.DomainException;
import app.mizan.platform.web.PageResponse;
import app.mizan.platform.web.Problems;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The approvals inbox and the one decision endpoint for every subject type (PRODUCT 6, SPEC 5.1). */
@RestController
@RequestMapping("/api/approval-requests")
@Tag(name = "Approvals", description = "Maker-checker requests of every subject type, decided level by level")
public class ApprovalRequestsController {

    private final ApprovalService approvals;
    private final CurrentUser currentUser;

    ApprovalRequestsController(ApprovalService approvals, CurrentUser currentUser) {
        this.approvals = approvals;
        this.currentUser = currentUser;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('approvals:read')")
    @Operation(summary = "List approval requests in the caller's entity scope, newest first (page is zero-based)",
            description = "mine=true lists only PENDING requests the caller may decide now (not the maker, no earlier "
                    + "decision on the request, a valid grant with the next level's permission for the entity and "
                    + "amount).")
    public PageResponse<ApprovalRequestDto> list(
            @RequestParam(name = "state", required = false) ApprovalState state,
            @RequestParam(name = "mine", defaultValue = "false") boolean mine,
            @RequestParam(name = "subjectType", required = false) String subjectType,
            @RequestParam(name = "category", required = false) String category,
            @RequestParam(name = "partyId", required = false) UUID partyId,
            @RequestParam(name = "escalated", required = false) Boolean escalated,
            @RequestParam(name = "page", defaultValue = "0") @Min(0) int page,
            @RequestParam(name = "size", defaultValue = "50") @Min(1) @Max(200) int size) {
        return approvals.list(state, mine, subjectType, category, partyId, escalated, currentUser.userId(), page, size);
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('approvals:read')")
    @Operation(summary = "One approval request with its decisions; the ETag is its version")
    public ResponseEntity<ApprovalRequestDto> get(@PathVariable("id") UUID id) {
        ApprovalRequestDto request = approvals.get(id, currentUser.userId())
                .orElseThrow(() -> DomainException.notFound("Approval request", id));
        return ResponseEntity.ok().header(HttpHeaders.ETAG, Problems.etag(request.version())).body(request);
    }

    @PostMapping("/{id}/decisions")
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "Approve or reject the next level of a request (If-Match: the request version)",
            description = "Needs the level's permission through a valid role grant (entity and amount cap included). "
                    + "The maker never decides, and one person decides at most one level of a request (409 "
                    + "segregation_of_duties). 412 stale_version when the request changed since it was read.")
    public ResponseEntity<ApprovalRequestDto> decide(@PathVariable("id") UUID id,
            @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
            @Valid @RequestBody ApprovalDecisionRequest body) {
        int expectedVersion = Problems.ifMatchVersion(ifMatch);
        UUID deciderId = currentUser.userId();
        approvals.decide(id, deciderId, body.decision(), body.reason(), body.evidence(), expectedVersion);
        ApprovalRequestDto decided = approvals.get(id, deciderId)
                .orElseThrow(() -> DomainException.notFound("Approval request", id));
        return ResponseEntity.ok().header(HttpHeaders.ETAG, Problems.etag(decided.version())).body(decided);
    }
}
