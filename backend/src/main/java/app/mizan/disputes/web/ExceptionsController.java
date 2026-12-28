package app.mizan.disputes.web;

import app.mizan.disputes.ExceptionState;
import app.mizan.disputes.ExceptionType;
import app.mizan.disputes.internal.DisputesQueries;
import app.mizan.disputes.internal.ExceptionsService;
import app.mizan.platform.entity.EntityContext;
import app.mizan.platform.web.CursorPage;
import app.mizan.platform.web.Problems;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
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

/**
 * Exceptions of the current legal entity (screen 14, with the expiring queue). Every endpoint works on the entity of
 * {@code EntityContext}; exceptions of other entities answer 404 (docs/spec/disputes.md section 10).
 */
@RestController
@RequestMapping("/api/exceptions")
@Tag(name = DisputesOpenApi.TAG, description = DisputesOpenApi.TAG_DESCRIPTION)
public class ExceptionsController {

    private final EntityContext entity;
    private final DisputesQueries queries;
    private final ExceptionsService exceptions;

    public ExceptionsController(EntityContext entity, DisputesQueries queries, ExceptionsService exceptions) {
        this.entity = entity;
        this.queries = queries;
        this.exceptions = exceptions;
    }

    @GetMapping
    @PreAuthorize(DisputesPermissions.HAS_DISPUTES_READ)
    @Operation(summary = "List exceptions, nearest deadline first (keyset pagination)",
            description = "Filters combine with AND. expiringWithinBusinessDays=N is the expiring queue: OPEN "
                    + "exceptions, and IN_CLAIM ones held by a DRAFT claim, with money at stake, whose deadline is "
                    + "today or within the next N business days of their calendar (the UI uses 5). Sorted by deadline "
                    + "date, then id; nextCursor is opaque.")
    public CursorPage<ExceptionDto> list(
            @RequestParam(name = "state", required = false) List<ExceptionState> states,
            @RequestParam(name = "type", required = false) List<ExceptionType> types,
            @RequestParam(name = "providerPartyId", required = false) UUID providerPartyId,
            @Parameter(description = "AWB prefix, ignoring case and spaces")
            @RequestParam(name = "awb", required = false) @Size(max = 64) String awb,
            @Parameter(description = "Only exceptions raised from this statement (added in the build phase)")
            @RequestParam(name = "statementId", required = false) UUID statementId,
            @RequestParam(name = "expiringWithinBusinessDays", required = false) @Min(0) @Max(60)
            Integer expiringWithinBusinessDays,
            @RequestParam(name = "cursor", required = false) @Size(max = 512) String cursor,
            @RequestParam(name = "limit", defaultValue = "50") @Min(1) @Max(200) int limit) {
        return queries.exceptions(entity.requireEntityId(), new DisputesQueries.ExceptionFilter(states, types,
                providerPartyId, awb, statementId, expiringWithinBusinessDays), cursor, limit);
    }

    @PostMapping("/{id}/dismiss")
    @PreAuthorize(DisputesPermissions.HAS_CLAIMS_MANAGE)
    @Operation(summary = "Dismiss an OPEN exception with a reason",
            description = "OPEN -> DISMISSED (terminal). 409 illegal_transition from any other state. The answer "
                    + "carries the new ETag.")
    public ResponseEntity<ExceptionDto> dismiss(
            @PathVariable UUID id,
            @Parameter(description = DisputesOpenApi.IF_MATCH, required = true)
            @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
            @Valid @RequestBody DismissRequest request) {
        int version = Problems.ifMatchVersion(ifMatch);
        UUID entityId = entity.requireEntityId();
        exceptions.dismiss(id, entityId, version, request.reason());
        ExceptionDto dto = queries.exception(id, entityId);
        return ResponseEntity.ok().eTag(Problems.etag(dto.version())).body(dto);
    }

    @PostMapping("/{id}/write-off-request")
    @PreAuthorize(DisputesPermissions.HAS_WRITEOFFS_REQUEST)
    @Operation(summary = "Request a write-off of what is left of an exception",
            description = "From EXPIRED, REJECTED, PARTIAL or ACCEPTED (claim settled): opens a WRITE_OFF approval "
                    + "for exposure minus recovered and moves the exception to WRITE_OFF_REQUESTED (WRITTEN_OFF at "
                    + "once when the policy auto-approves). 409 illegal_transition otherwise, approval_pending when "
                    + "one is pending.")
    public ResponseEntity<ExceptionDto> requestWriteOff(
            @PathVariable UUID id,
            @Parameter(description = DisputesOpenApi.IF_MATCH, required = true)
            @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
            @Valid @RequestBody WriteOffRequest request) {
        int version = Problems.ifMatchVersion(ifMatch);
        UUID entityId = entity.requireEntityId();
        exceptions.requestWriteOff(id, entityId, version, request.reason());
        ExceptionDto dto = queries.exception(id, entityId);
        return ResponseEntity.status(HttpStatus.ACCEPTED).eTag(Problems.etag(dto.version())).body(dto);
    }
}
