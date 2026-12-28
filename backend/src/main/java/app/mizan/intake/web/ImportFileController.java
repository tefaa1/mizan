package app.mizan.intake.web;

import app.mizan.intake.ImportFileState;
import app.mizan.intake.StatementKind;
import app.mizan.intake.web.ImportFileDtos.ImportFileDetail;
import app.mizan.intake.web.ImportFileDtos.ImportFileGrid;
import app.mizan.intake.web.ImportFileDtos.ImportFileUploadResponse;
import app.mizan.intake.web.ImportFileDtos.ImportFileView;
import app.mizan.intake.web.ImportFileDtos.SpotCheckRequest;
import app.mizan.intake.web.ImportFileDtos.SpotCheckView;
import app.mizan.intake.web.TemplateDtos.TemplateMappingRequest;
import app.mizan.intake.web.TemplateDtos.TemplateMappingResponse;
import app.mizan.intake.internal.pipeline.IntakeReads;
import app.mizan.intake.internal.pipeline.IntakeService;
import app.mizan.intake.internal.pipeline.IntakeWorkbench;
import app.mizan.intake.internal.pipeline.Views;
import app.mizan.platform.entity.EntityContext;
import app.mizan.platform.web.Idempotent;
import app.mizan.platform.web.PageResponse;
import app.mizan.platform.web.Problems;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * Import center and template mapper endpoints (SPEC 5.4, screens 7 and 8). The current entity is the request's
 * ({@code X-Mizan-Entity} or the tenant's primary entity); docs/spec/intake.md section 8 describes each flow.
 */
@RestController
@RequestMapping("/api/import-files")
@Tag(name = IntakeOpenApi.TAG, description = IntakeOpenApi.TAG_DESCRIPTION)
public class ImportFileController {

    private final IntakeService intake;
    private final IntakeReads reads;
    private final IntakeWorkbench workbench;
    private final EntityContext entityContext;

    public ImportFileController(IntakeService intake, IntakeReads reads, IntakeWorkbench workbench,
            EntityContext entityContext) {
        this.intake = intake;
        this.reads = reads;
        this.workbench = workbench;
        this.entityContext = entityContext;
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Idempotent
    @PreAuthorize(IntakePermissions.HAS_INTAKE_UPLOAD + " or hasAuthority('cash:manage')")
    @Operation(summary = "Upload a statement file (CSV, XLSX or MT940, at most 25 MB)",
            description = "Stores the bytes, creates the file UPLOADED and enqueues intake.process-file; progress is "
                    + "published on the SSE topic ingestion. The same bytes already imported for the current entity "
                    + "(and not REJECTED) answer 200 with that file and duplicateOf. kind and counterpartyPartyId "
                    + "are hints (form fields) for files whose layout no ACTIVE template fixes. 413 payload_too_large, "
                    + "400 empty_file, 422 kind_not_supported or counterparty_unknown for a bad hint.",
            parameters = @Parameter(name = IntakeOpenApi.IDEMPOTENCY_KEY, in = ParameterIn.HEADER, required = true,
                    description = IntakeOpenApi.IDEMPOTENCY_KEY_DESCRIPTION,
                    schema = @Schema(type = "string", maxLength = 128)))
    @ApiResponse(responseCode = "201", description = "A new file")
    @ApiResponse(responseCode = "200", description = "The same bytes were already imported: the existing file")
    public ResponseEntity<ImportFileUploadResponse> upload(
            @RequestPart("file") MultipartFile file,
            @Parameter(description = "Statement kind hint")
            @RequestParam(name = "kind", required = false) StatementKind kind,
            @Parameter(description = "Counterparty hint (a provider or bank party)")
            @RequestParam(name = "counterpartyPartyId", required = false) UUID counterpartyPartyId) {
        // r2a 7.6: the custodian (cash:manage) uploads cash counts only
        boolean uploader = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication()
                .getAuthorities().stream().anyMatch(a -> IntakePermissions.INTAKE_UPLOAD.equals(a.getAuthority()));
        if (!uploader && kind != StatementKind.CASH_COUNT) {
            throw app.mizan.platform.web.DomainException.forbidden("forbidden", "Only cash counts can be uploaded with cash:manage.");
        }
        IntakeService.Uploaded uploaded = intake.uploadOverHttp(entityContext.requireEntityId(), file, kind,
                counterpartyPartyId);
        ImportFileView view = Views.file(uploaded.file());
        return uploaded.duplicate()
                ? ResponseEntity.ok(new ImportFileUploadResponse(view, view.id()))
                : ResponseEntity.status(HttpStatus.CREATED).body(new ImportFileUploadResponse(view, null));
    }

    @GetMapping
    @PreAuthorize(IntakePermissions.HAS_INTAKE_READ)
    @Operation(summary = "List import files of the current entity, newest first (page is zero-based)")
    public PageResponse<ImportFileView> list(
            @RequestParam(name = "state", required = false) List<ImportFileState> state,
            @RequestParam(name = "kind", required = false) StatementKind kind,
            @RequestParam(name = "counterpartyPartyId", required = false) UUID counterpartyPartyId,
            @Parameter(description = "Substring of the file name (canonicalized)")
            @RequestParam(name = "q", required = false) @Size(max = 200) String q,
            @RequestParam(name = "page", defaultValue = "0") @Min(0) int page,
            @RequestParam(name = "size", defaultValue = "50") @Min(1) @Max(200) int size) {
        return reads.files(state, kind, counterpartyPartyId, q, page, size);
    }

    @GetMapping("/{id}")
    @PreAuthorize(IntakePermissions.HAS_INTAKE_READ)
    @Operation(summary = "Get an import file with its oracle report, row errors, template and spot check",
            description = "ETag: the file's version. 404 import_file_not_found.")
    public ResponseEntity<ImportFileDetail> get(@PathVariable UUID id) {
        ImportFileDetail detail = reads.detail(id);
        return ResponseEntity.ok().eTag(Problems.etag(reads.fileVersion(id))).body(detail);
    }

    @GetMapping("/{id}/grid")
    @PreAuthorize(IntakePermissions.HAS_INTAKE_READ)
    @Operation(summary = "Raw cells of a file for the mapper: 200 rows of one sheet from fromRow",
            description = "sheet defaults to the first visible sheet (CSV and MT940 have one unnamed sheet). "
                    + "404 sheet_not_found; 409 file_unreadable when the file was REJECTED before it could be read.")
    public ImportFileGrid grid(
            @PathVariable UUID id,
            @RequestParam(name = "sheet", required = false) @Size(max = 31) String sheet,
            @Parameter(description = "First row returned (1-based)")
            @RequestParam(name = "fromRow", defaultValue = "1") @Min(1) int fromRow) {
        return reads.grid(id, sheet, fromRow);
    }

    @PostMapping("/{id}/mapping")
    @PreAuthorize(IntakePermissions.HAS_TEMPLATES_AUTHOR)
    @Operation(summary = "Save a mapping as a DRAFT template and preview it on the file",
            description = "Creates a DRAFT (201: a new template, or the next version of baseTemplateId's family) or "
                    + "updates draftTemplateId (200, its version increases), then parses the file with it and runs "
                    + "the oracle without changing the file. 422 invalid_template with the DSL problems, 409 "
                    + "template_not_draft, 409 file_busy while the pipeline runs on the file, 409 file_unreadable.")
    @ApiResponse(responseCode = "201", description = "A new DRAFT")
    @ApiResponse(responseCode = "200", description = "The DRAFT was updated")
    public ResponseEntity<TemplateMappingResponse> map(
            @PathVariable UUID id,
            @Valid @RequestBody TemplateMappingRequest request) {
        IntakeWorkbench.Mapped mapped = workbench.map(id, request);
        return ResponseEntity.status(mapped.created() ? HttpStatus.CREATED : HttpStatus.OK).body(mapped.response());
    }

    @PostMapping("/{id}/spot-check")
    @PreAuthorize(IntakePermissions.HAS_INTAKE_UPLOAD)
    @Operation(summary = "Open the 5-row spot check of an UNVERIFIED parse (a SPOT_CHECK approval)",
            description = "For an UNVERIFIED file, or with templateId = a DRAFT or SUSPENDED template whose last "
                    + "preview, on this file, was UNVERIFIED. Answers the open check when one exists (200) or "
                    + "opens it (201). It is decided through POST /api/approval-requests/{id}/decisions by "
                    + "someone holding intake:spotcheck who is not the template author. 409 spot_check_not_applicable.")
    @ApiResponse(responseCode = "201", description = "A new spot check")
    @ApiResponse(responseCode = "200", description = "The open spot check")
    public ResponseEntity<SpotCheckView> spotCheck(
            @PathVariable UUID id,
            @Valid @RequestBody(required = false) SpotCheckRequest request) {
        IntakeWorkbench.SpotCheck check = workbench.spotCheck(id, request == null ? null : request.templateId());
        return ResponseEntity.status(check.opened() ? HttpStatus.CREATED : HttpStatus.OK).body(check.view());
    }
}
