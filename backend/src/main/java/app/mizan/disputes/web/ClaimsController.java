package app.mizan.disputes.web;

import app.mizan.disputes.ClaimState;
import app.mizan.disputes.internal.ClaimsService;
import app.mizan.disputes.internal.DisputesQueries;
import app.mizan.disputes.internal.EvidenceService;
import app.mizan.platform.entity.EntityContext;
import app.mizan.platform.web.Idempotent;
import app.mizan.platform.web.PageResponse;
import app.mizan.platform.web.Problems;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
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
 * Claims against providers of the current legal entity (screens 15-16): creation from OPEN exceptions, submission with
 * the frozen evidence and the simulated e-mail, acknowledgement, recoveries, accepted rejections and the evidence
 * documents (docs/spec/disputes.md section 10). Commands take If-Match of the claim; answers carry the new ETag.
 */
@RestController
@RequestMapping("/api/claims")
@Tag(name = DisputesOpenApi.TAG, description = DisputesOpenApi.TAG_DESCRIPTION)
public class ClaimsController {

    private final EntityContext entity;
    private final DisputesQueries queries;
    private final ClaimsService claims;
    private final EvidenceService evidence;

    public ClaimsController(EntityContext entity, DisputesQueries queries, ClaimsService claims,
            EvidenceService evidence) {
        this.entity = entity;
        this.queries = queries;
        this.claims = claims;
        this.evidence = evidence;
    }

    @PostMapping
    @PreAuthorize(DisputesPermissions.HAS_CLAIMS_MANAGE)
    @Operation(summary = "Create a DRAFT claim from OPEN exceptions of one provider",
            description = "201 with Location and ETag. 409 claim_lines_invalid when an exception is not OPEN, has "
                    + "nothing to claim, is past its deadline, or differs in provider or currency.")
    public ResponseEntity<ClaimDto> create(@Valid @RequestBody CreateClaimRequest request) {
        UUID entityId = entity.requireEntityId();
        UUID id = claims.create(entityId, request.exceptionIds(), request.note());
        ClaimDto dto = queries.claim(id, entityId);
        return ResponseEntity.created(URI.create("/api/claims/" + id)).eTag(Problems.etag(dto.version())).body(dto);
    }

    @GetMapping
    @PreAuthorize(DisputesPermissions.HAS_DISPUTES_READ)
    @Operation(summary = "List claims, newest first (page is zero-based)")
    public PageResponse<ClaimSummaryDto> list(
            @RequestParam(name = "state", required = false) List<ClaimState> states,
            @RequestParam(name = "providerPartyId", required = false) UUID providerPartyId,
            @RequestParam(name = "page", defaultValue = "0") @Min(0) int page,
            @RequestParam(name = "size", defaultValue = "50") @Min(1) @Max(200) int size) {
        return queries.claims(entity.requireEntityId(), states, providerPartyId, page, size);
    }

    @GetMapping("/{id}")
    @PreAuthorize(DisputesPermissions.HAS_DISPUTES_READ)
    @Operation(summary = "A claim with its lines and recoveries (ETag = version)")
    public ResponseEntity<ClaimDto> get(@PathVariable UUID id) {
        return withEtag(HttpStatus.OK, queries.claim(id, entity.requireEntityId()));
    }

    @PostMapping("/{id}/submit")
    @PreAuthorize(DisputesPermissions.HAS_CLAIMS_MANAGE)
    @Operation(summary = "Submit a DRAFT claim: freeze the evidence pack and CSV and queue the e-mail",
            description = "DRAFT -> SUBMITTED. Stores the EVIDENCE_PACK and EVIDENCE_CSV documents and queues an "
                    + "EMAIL with the CSV and the pack attached in the simulated outbox; nothing leaves the machine.")
    public ResponseEntity<ClaimDto> submit(
            @PathVariable UUID id,
            @Parameter(description = DisputesOpenApi.IF_MATCH, required = true)
            @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
            @Valid @RequestBody(required = false) SubmitClaimRequest request) {
        int version = Problems.ifMatchVersion(ifMatch);
        UUID entityId = entity.requireEntityId();
        claims.submit(id, entityId, version, request == null ? null : request.digits());
        return withEtag(HttpStatus.OK, queries.claim(id, entityId));
    }

    @PostMapping("/{id}/acknowledge")
    @PreAuthorize(DisputesPermissions.HAS_CLAIMS_MANAGE)
    @Operation(summary = "Record the provider's acknowledgement (date and reference)",
            description = "SUBMITTED | ESCALATED -> ACKNOWLEDGED. Restarts the response clock after an escalation.")
    public ResponseEntity<ClaimDto> acknowledge(
            @PathVariable UUID id,
            @Parameter(description = DisputesOpenApi.IF_MATCH, required = true)
            @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
            @Valid @RequestBody AcknowledgeClaimRequest request) {
        int version = Problems.ifMatchVersion(ifMatch);
        UUID entityId = entity.requireEntityId();
        claims.acknowledge(id, entityId, version, request.acknowledgedOn(), request.providerReference());
        return withEtag(HttpStatus.OK, queries.claim(id, entityId));
    }

    @PostMapping("/{id}/lines/{exceptionId}/decision")
    @PreAuthorize(DisputesPermissions.HAS_CLAIMS_MANAGE)
    @Operation(summary = "Record the provider's decision on one line without a response file",
            description = "Added in the build phase (O-1). For a held, undecided line of a sent claim: 0 = REJECTED, "
                    + "the claimed amount = ACCEPTED, anything between = PARTIAL. A SUBMITTED claim is acknowledged "
                    + "implicitly; the claim becomes RESPONDED.")
    public ResponseEntity<ClaimDto> decideLine(
            @PathVariable UUID id,
            @PathVariable UUID exceptionId,
            @Parameter(description = DisputesOpenApi.IF_MATCH, required = true)
            @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
            @Valid @RequestBody DecideLineRequest request) {
        int version = Problems.ifMatchVersion(ifMatch);
        UUID entityId = entity.requireEntityId();
        claims.decideLine(id, entityId, version, exceptionId, request.acceptedMinor(), request.reasonCode(),
                request.decidedOn());
        return withEtag(HttpStatus.OK, queries.claim(id, entityId));
    }

    @PostMapping("/{id}/recoveries")
    @Idempotent
    @PreAuthorize(DisputesPermissions.HAS_CLAIMS_MANAGE)
    @Operation(summary = "Record a recovery (credit note, statement adjustment, bank transfer or lump sum)",
            description = "201 with the recovery (202 for a LUMP_SUM, which waits for its LUMP_SUM_ALLOCATION "
                    + "approval); the ETag is the claim's new version. Allocations never exceed a line's claimable "
                    + "amount (409 over_recovery) or the recovery amount (409 allocation_exceeds_open_amount). "
                    + "Without allocations, only an amount equal to the outstanding accepted total is allocated "
                    + "automatically (else 409 allocation_required).")
    public ResponseEntity<RecoveryDto> recordRecovery(
            @PathVariable UUID id,
            @Parameter(description = DisputesOpenApi.IF_MATCH, required = true)
            @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
            @Parameter(description = DisputesOpenApi.IDEMPOTENCY_KEY, required = true)
            @RequestHeader("Idempotency-Key") @Size(min = 1, max = 128) String idempotencyKey,
            @Valid @RequestBody RecordRecoveryRequest request) {
        int version = Problems.ifMatchVersion(ifMatch);
        UUID entityId = entity.requireEntityId();
        ClaimsService.RecoveryResult result = claims.recordRecovery(id, entityId, version, request);
        ClaimDto claim = queries.claim(id, entityId);
        RecoveryDto dto = claim.recoveries().stream().filter(r -> r.id().equals(result.recoveryId())).findFirst()
                .orElseThrow();
        return ResponseEntity.status(result.pendingApproval() ? HttpStatus.ACCEPTED : HttpStatus.CREATED)
                .location(URI.create("/api/claims/" + id))
                .eTag(Problems.etag(claim.version())).body(dto);
    }

    @PostMapping("/{id}/lines/{exceptionId}/accept-rejection")
    @PreAuthorize(DisputesPermissions.HAS_CLAIMS_ACCEPT_REJECTION)
    @Operation(summary = "Accept the provider's rejection of a line (finance manager)",
            description = "For a REJECTED or PARTIAL line: the refused amount is not pursued and nothing is booked. "
                    + "The claim closes once every line is RECOVERED, WRITTEN_OFF, EXPIRED or an accepted rejection.")
    public ResponseEntity<ClaimDto> acceptRejection(
            @PathVariable UUID id,
            @PathVariable UUID exceptionId,
            @Parameter(description = DisputesOpenApi.IF_MATCH, required = true)
            @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
            @Valid @RequestBody(required = false) AcceptRejectionRequest request) {
        int version = Problems.ifMatchVersion(ifMatch);
        UUID entityId = entity.requireEntityId();
        claims.acceptRejection(id, entityId, version, exceptionId, request == null ? null : request.note());
        return withEtag(HttpStatus.OK, queries.claim(id, entityId));
    }

    @GetMapping("/{id}/evidence-pack")
    @PreAuthorize(DisputesPermissions.HAS_DISPUTES_READ)
    @Operation(summary = "The bilingual print-styled evidence pack (HTML)",
            description = "A DRAFT claim renders a preview with the requested digits; from submission on, the stored "
                    + "EVIDENCE_PACK document is returned as sent and digits is ignored.")
    @ApiResponse(responseCode = "200", description = "text/html; charset=UTF-8",
            content = @Content(mediaType = "text/html", schema = @Schema(type = "string")))
    public ResponseEntity<String> evidencePack(
            @PathVariable UUID id,
            @RequestParam(name = "digits", required = false) EvidenceDigits digits) {
        EvidenceService.Rendered pack = evidence.pack(id, entity.requireEntityId(), digits);
        ResponseEntity.BodyBuilder response = ResponseEntity.ok()
                .contentType(new MediaType("text", "html", StandardCharsets.UTF_8))
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.inline()
                        .filename(pack.fileName()).build().toString());
        if (pack.etag() != null) {
            response.eTag(pack.etag());
        }
        return response.body(new String(pack.content(), StandardCharsets.UTF_8));
    }

    @GetMapping("/{id}/evidence.csv")
    @PreAuthorize(DisputesPermissions.HAS_DISPUTES_READ)
    @Operation(summary = "The CSV of the statement rows the claim cites (CSV injection escaped)",
            description = "UTF-8 with a byte order mark, CRLF line ends, RFC 4180 quoting; a cell starting with =, +, "
                    + "-, @, tab or carriage return is prefixed with an apostrophe. A DRAFT claim renders it, a "
                    + "submitted claim returns the stored EVIDENCE_CSV document.")
    @ApiResponse(responseCode = "200", description = "text/csv; charset=UTF-8 (attachment)",
            content = @Content(mediaType = "text/csv", schema = @Schema(type = "string", format = "binary")))
    public ResponseEntity<byte[]> evidenceCsv(@PathVariable UUID id) {
        EvidenceService.Rendered csv = evidence.csv(id, entity.requireEntityId());
        ResponseEntity.BodyBuilder response = ResponseEntity.ok()
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename(csv.fileName()).build().toString());
        if (csv.etag() != null) {
            response.eTag(csv.etag());
        }
        return response.body(csv.content());
    }

    private static ResponseEntity<ClaimDto> withEtag(HttpStatus status, ClaimDto dto) {
        return ResponseEntity.status(status).eTag(Problems.etag(dto.version())).body(dto);
    }
}
