package app.mizan.tax.web;

import app.mizan.platform.entity.EntityContext;
import app.mizan.platform.web.DomainException;
import app.mizan.platform.web.Idempotent;
import app.mizan.platform.web.PageResponse;
import app.mizan.platform.web.Problems;
import app.mizan.tax.internal.TaxEvidence;
import app.mizan.tax.internal.VatReturns;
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
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * VAT and WHT returns and the tax evidence views (r2b 6.3 T1-T6).
 */
@RestController
@Tag(name = "Tax", description = "Effective-dated tax codes with their sources (verify per client)")
public class VatReturnsController {

    private final EntityContext entity;
    private final VatReturns returns;
    private final TaxEvidence evidence;

    VatReturnsController(EntityContext entity, VatReturns returns, TaxEvidence evidence) {
        this.entity = entity;
        this.returns = returns;
        this.evidence = evidence;
    }

    @GetMapping("/api/vat-returns")
    @PreAuthorize("hasAuthority('tax:read')")
    @Operation(summary = "List VAT and WHT returns", description = "Newest period first.")
    public PageResponse<VatReturnSummary> list(
            @RequestParam(name = "kind", required = false) String kind,
            @RequestParam(name = "state", required = false) String state,
            @RequestParam(name = "page", required = false) Integer page,
            @RequestParam(name = "size", required = false) Integer size) {
        int s = size == null ? 50 : Math.max(1, Math.min(size, 200));
        return returns.list(entity.requireEntityId(), kind, state, page == null ? 0 : Math.max(0, page), s);
    }

    @PostMapping("/api/vat-returns")
    @PreAuthorize("hasAuthority('tax:prepare')")
    @Operation(summary = "Build or rebuild a return",
            description = "201 for a new DRAFT, 200 for a rebuilt DRAFT or REVIEWED return (back to DRAFT). VAT: the "
                    + "month; WHT: the last month of a calendar quarter (422 not_quarter_end). 409 period_not_ended, "
                    + "tax_return_locked, previous_return_open. A KSA entity gets a coverage-only DRAFT without boxes.")
    public ResponseEntity<VatReturnDetail> build(
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestBody VatReturnBuildRequest request) {
        if (request == null || request.kind() == null || request.periodId() == null) {
            throw DomainException.badRequest("validation_failed", "kind and periodId are required.");
        }
        UUID entityId = entity.requireEntityId();
        VatReturns.Built built = returns.build(entityId, request.kind(), request.periodId());
        VatReturnDetail detail = returns.detail(entityId, built.id(), null, null, null, null);
        return ResponseEntity.status(built.created() ? HttpStatus.CREATED : HttpStatus.OK)
                .location(URI.create("/api/vat-returns/" + built.id()))
                .eTag(Problems.etag(detail.version())).body(detail);
    }

    @GetMapping("/api/vat-returns/{id}")
    @PreAuthorize("hasAuthority('tax:read')")
    @Operation(summary = "Read a return, or a page of its lines with box/taxCode",
            description = "A LOCKED return re-canonicalizes its stored snapshot (snapshotVerified) and re-derives its "
                    + "boxes from the ledger with the stored watermark (ledgerTiesOut). With `box` (and optionally "
                    + "`taxCode`, `cursor`, `limit` up to 200) `lines` is the drill-down page; 422 box_required.")
    public ResponseEntity<VatReturnDetail> get(
            @PathVariable("id") UUID id,
            @RequestParam(name = "box", required = false) String box,
            @RequestParam(name = "taxCode", required = false) String taxCode,
            @RequestParam(name = "cursor", required = false) String cursor,
            @RequestParam(name = "limit", required = false) Integer limit) {
        VatReturnDetail detail = returns.detail(entity.requireEntityId(), id, box, taxCode, cursor, limit);
        return ResponseEntity.ok().eTag(Problems.etag(detail.version())).body(detail);
    }

    @PostMapping("/api/vat-returns/{id}/transitions")
    @PreAuthorize("hasAnyAuthority('tax:prepare', 'tax:lock')")
    @Operation(summary = "Review, reopen, lock or file a return",
            description = "If-Match. to DRAFT needs tax:prepare; REVIEWED, LOCKED and FILED need tax:lock. LOCK "
                    + "stores the hashed snapshot and watermark, submits the settlement event and requests the TAX "
                    + "payment. 409 illegal_transition, coverage_unresolved, box_map_missing, tax_return_out_of_order,"
                    + " tax_return_locked; 422 filing_reference_invalid.")
    public ResponseEntity<VatReturnDetail> transition(
            @PathVariable("id") UUID id,
            @RequestHeader(name = "If-Match", required = false) String ifMatch,
            @RequestBody VatReturnTransitionRequest request) {
        int version = Problems.ifMatchVersion(ifMatch);
        UUID entityId = entity.requireEntityId();
        returns.transition(entityId, id, version, request == null ? null : request.to(),
                request == null ? null : request.filingReference(), request == null ? null : request.filedOn());
        VatReturnDetail detail = returns.detail(entityId, id, null, null, null, null);
        return ResponseEntity.ok().eTag(Problems.etag(detail.version())).body(detail);
    }

    @GetMapping("/api/tax-evidence")
    @PreAuthorize("hasAuthority('tax:read')")
    @Operation(summary = "Fee-invoice tie-out or output coverage",
            description = "`view=FEE_INVOICES&keyMonth=yyyy-mm` (default: the month before today's) or "
                    + "`view=OUTPUT_COVERAGE&periodId=...` (findings, counts and the report \"VAT return vs "
                    + "authority documents\" in `coverage.comparison`). 422 view_required.")
    public TaxEvidenceView evidence(
            @RequestParam(name = "view", required = false) String view,
            @RequestParam(name = "keyMonth", required = false) String keyMonth,
            @RequestParam(name = "periodId", required = false) UUID periodId) {
        UUID entityId = entity.requireEntityId();
        if ("FEE_INVOICES".equals(view)) {
            String month = keyMonth == null || keyMonth.isBlank() ? evidence.defaultKeyMonth() : keyMonth;
            return new TaxEvidenceView(view, month, null, evidence.feeInvoices(entityId, month), null, null);
        }
        if ("OUTPUT_COVERAGE".equals(view)) {
            if (periodId == null) {
                throw DomainException.badRequest("validation_failed", "periodId is required for OUTPUT_COVERAGE.");
            }
            var coverage = evidence.coverage(entityId, periodId);
            List<tools.jackson.databind.JsonNode> findings = new java.util.ArrayList<>();
            coverage.path("findings").forEach(findings::add);
            return new TaxEvidenceView(view, null, periodId, null, findings, coverage);
        }
        throw new DomainException("view_required", "view must be FEE_INVOICES or OUTPUT_COVERAGE.",
                HttpStatus.UNPROCESSABLE_CONTENT);
    }

    @PostMapping("/api/tax-evidence/resolutions")
    @PreAuthorize("hasAuthority('tax:prepare')")
    @Idempotent
    @Operation(summary = "Confirm a fee invoice or resolve a coverage finding",
            description = "`{kind: FEE_INVOICE_CONFIRM, feeinvKey, documentId}` (409 tieout_not_candidate) or "
                    + "`{kind: COVERAGE_RESOLUTION, periodId, findingKey, resolution LINKED|EXPLAINED, documentRef?, "
                    + "reasonCode?, note}` (404 finding_not_found, 409 tax_return_locked). Needs Idempotency-Key.")
    public TaxEvidenceView resolve(
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestBody TaxEvidenceResolutionRequest request) {
        UUID entityId = entity.requireEntityId();
        if (request != null && "FEE_INVOICE_CONFIRM".equals(request.kind())) {
            var row = evidence.confirmFeeInvoice(entityId, request.feeinvKey(), request.documentId());
            return new TaxEvidenceView("FEE_INVOICES", row.path("keyMonth").asString(), null, List.of(row), null,
                    null);
        }
        if (request != null && "COVERAGE_RESOLUTION".equals(request.kind())) {
            var finding = evidence.resolve(entityId, request.periodId(), request.findingKey(), request.resolution(),
                    request.documentRef(), request.reasonCode(), request.note());
            return new TaxEvidenceView("OUTPUT_COVERAGE", null, request.periodId(), null, List.of(finding), null);
        }
        throw DomainException.badRequest("validation_failed", "kind must be FEE_INVOICE_CONFIRM or "
                + "COVERAGE_RESOLUTION.");
    }
}
