package app.mizan.intake.web;

import app.mizan.intake.StatementKind;
import app.mizan.intake.StatementState;
import app.mizan.intake.web.StatementDtos.ChangeType;
import app.mizan.intake.web.StatementDtos.StatementDetail;
import app.mizan.intake.web.StatementDtos.StatementDiffView;
import app.mizan.intake.web.StatementDtos.StatementView;
import app.mizan.intake.internal.pipeline.IntakeReads;
import app.mizan.platform.web.PageResponse;
import app.mizan.platform.web.Problems;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Statements and their revisions (SPEC 5.4, screen 9) of the current entity. */
@RestController
@RequestMapping("/api/statements")
@Tag(name = IntakeOpenApi.TAG, description = IntakeOpenApi.TAG_DESCRIPTION)
public class StatementController {

    private final IntakeReads reads;

    public StatementController(IntakeReads reads) {
        this.reads = reads;
    }

    @GetMapping
    @PreAuthorize(IntakePermissions.HAS_INTAKE_READ)
    @Operation(summary = "List statements, latest statement date first (page is zero-based)",
            description = "Published revisions only unless includePending (PENDING and REJECTED revisions are shown "
                    + "in the import center). from/to filter the statement date.")
    public PageResponse<StatementView> list(
            @RequestParam(name = "kind", required = false) StatementKind kind,
            @RequestParam(name = "counterpartyPartyId", required = false) UUID counterpartyPartyId,
            @RequestParam(name = "state", required = false) List<StatementState> state,
            @RequestParam(name = "from", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
            LocalDate from,
            @RequestParam(name = "to", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
            LocalDate to,
            @Parameter(description = "Statement ref or key (prefix match)")
            @RequestParam(name = "q", required = false) @Size(max = 200) String q,
            @RequestParam(name = "includePending", defaultValue = "false") boolean includePending,
            @RequestParam(name = "page", defaultValue = "0") @Min(0) int page,
            @RequestParam(name = "size", defaultValue = "50") @Min(1) @Max(200) int size) {
        return reads.statements(kind, counterpartyPartyId, state, from, to, q, includePending, page, size);
    }

    @GetMapping("/{id}")
    @PreAuthorize(IntakePermissions.HAS_INTAKE_READ)
    @Operation(summary = "Get a statement: header, declared and computed totals, and a page of lines",
            description = "Lines in line order, keyset paginated (cursor from the previous page's nextCursor). "
                    + "ETag: the statement's version. 404 statement_not_found; 400 invalid_cursor.")
    public ResponseEntity<StatementDetail> get(
            @PathVariable UUID id,
            @RequestParam(name = "cursor", required = false) @Size(max = 200) String cursor,
            @RequestParam(name = "limit", defaultValue = "200") @Min(1) @Max(500) int limit) {
        StatementDetail detail = reads.statement(id, cursor, limit);
        return ResponseEntity.ok().eTag(Problems.etag(reads.statementVersion(id))).body(detail);
    }

    @GetMapping("/{id}/diff")
    @PreAuthorize(IntakePermissions.HAS_INTAKE_READ)
    @Operation(summary = "Diff a statement revision against the previous one (or against another revision)",
            description = "Lines are compared by lineKey; changes are keyset paginated by lineKey. against must be "
                    + "a revision of the same business key (409 not_a_revision); revision 1 without against answers "
                    + "409 no_previous_revision.")
    public StatementDiffView diff(
            @PathVariable UUID id,
            @RequestParam(name = "against", required = false) UUID against,
            @RequestParam(name = "change", required = false) List<ChangeType> change,
            @RequestParam(name = "cursor", required = false) @Size(max = 200) String cursor,
            @RequestParam(name = "limit", defaultValue = "200") @Min(1) @Max(500) int limit) {
        return reads.diff(id, against, change, cursor, limit);
    }
}
