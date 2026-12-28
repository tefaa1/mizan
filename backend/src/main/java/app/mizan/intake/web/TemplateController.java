package app.mizan.intake.web;

import app.mizan.intake.StatementKind;
import app.mizan.intake.internal.template.TemplateState;
import app.mizan.intake.web.TemplateDtos.ActivateTemplateRequest;
import app.mizan.intake.web.TemplateDtos.ImportTemplateView;
import app.mizan.intake.internal.pipeline.IntakeReads;
import app.mizan.intake.internal.pipeline.IntakeWorkbench;
import app.mizan.intake.internal.pipeline.Views;
import app.mizan.platform.web.PageResponse;
import app.mizan.platform.web.Problems;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.util.List;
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

/** Template versions (SPEC 5.4, screen 8). Templates are tenant-wide. */
@RestController
@RequestMapping("/api/templates")
@Tag(name = IntakeOpenApi.TAG, description = IntakeOpenApi.TAG_DESCRIPTION)
public class TemplateController {

    private final IntakeWorkbench workbench;
    private final IntakeReads reads;

    public TemplateController(IntakeWorkbench workbench, IntakeReads reads) {
        this.workbench = workbench;
        this.reads = reads;
    }

    @PostMapping("/{id}/activate")
    @PreAuthorize(IntakePermissions.HAS_TEMPLATES_ACTIVATE)
    @Operation(summary = "Activate a template version",
            description = "A DRAFT needs a VERIFIED preview, or an UNVERIFIED one whose spot check passed (409 "
                    + "template_not_verified); a SUSPENDED version needs a reason. The family's ACTIVE version and "
                    + "older DRAFTs are retired, and NEEDS_MAPPING files with the template's fingerprint are "
                    + "processed again. 409 fingerprint_in_use when another family's ACTIVE version has the same "
                    + "fingerprint; 409 invalid_transition unless DRAFT or SUSPENDED; 409 preview_stale when the "
                    + "template changed after its preview. Answers the template with its new ETag.")
    public ResponseEntity<ImportTemplateView> activate(
            @PathVariable UUID id,
            @Parameter(description = IntakeOpenApi.IF_MATCH_DESCRIPTION, required = true)
            @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
            @Valid @RequestBody(required = false) ActivateTemplateRequest request) {
        ImportTemplateView view = Views.template(workbench.activate(id, ifMatch, request == null ? null
                : request.reason()));
        return ResponseEntity.ok().eTag(Problems.etag(view.version())).body(view);
    }

    @GetMapping
    @PreAuthorize(IntakePermissions.HAS_INTAKE_READ)
    @Operation(summary = "List template versions, ACTIVE first then by name and version (page is zero-based)")
    public PageResponse<ImportTemplateView> list(
            @RequestParam(name = "state", required = false) List<TemplateState> state,
            @RequestParam(name = "kind", required = false) StatementKind kind,
            @RequestParam(name = "counterpartyPartyId", required = false) UUID counterpartyPartyId,
            @RequestParam(name = "familyId", required = false) UUID familyId,
            @RequestParam(name = "page", defaultValue = "0") @Min(0) int page,
            @RequestParam(name = "size", defaultValue = "50") @Min(1) @Max(200) int size) {
        return reads.templates(state, kind, counterpartyPartyId, familyId, page, size);
    }
}
