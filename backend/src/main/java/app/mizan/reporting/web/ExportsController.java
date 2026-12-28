package app.mizan.reporting.web;

import app.mizan.platform.entity.EntityContext;
import app.mizan.platform.web.CursorPage;
import app.mizan.platform.web.DomainException;
import app.mizan.platform.web.PageResponse;
import app.mizan.reporting.ExportJob;
import app.mizan.reporting.ExportRequest;
import app.mizan.reporting.JournalFeedEntry;
import app.mizan.reporting.internal.Exports;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Exports and the journal feed (screen 22). */
@RestController
@Tag(name = ReportingApiDocs.TAG, description = ReportingApiDocs.TAG_DESCRIPTION)
public class ExportsController {

    private final Exports exports;
    private final EntityContext entities;

    ExportsController(Exports exports, EntityContext entities) {
        this.exports = exports;
        this.entities = entities;
    }

    @PostMapping("/api/exports")
    @PreAuthorize("hasAuthority('exports:run')")
    @Operation(summary = "Export a period's journals (GENERIC_CSV, JSON_FEED or ZOHO_BOOKS_JOURNAL_CSV) with the tie-out",
            description = """
                    Built at once and stored as a document (kind EXPORT, subject key \
                    export:{target}:{entityId}:{period}:{version}, SHA-256). Idempotent: when the content equals the \
                    latest version's, that export is answered with 200; otherwise a new version is created (201). \
                    Finance-ops mode leaves out bank-side journals and the opening balances; non-exportable accounts \
                    (opening balance clearing) never appear. 404 period_not_found.""")
    public ResponseEntity<ExportJob> create(@Valid @RequestBody ExportRequest request) {
        UUID entityId = entities.requireEntityId();
        Exports.Created created;
        try {
            created = exports.create(entityId, request.target(), request.period(), request.effectiveScope());
        } catch (DomainException e) {
            if (!e.code().equals("duplicate")) {
                throw e;
            }
            // a concurrent request stored the same version first: the retry finds it
            created = exports.create(entityId, request.target(), request.period(), request.effectiveScope());
        }
        return ResponseEntity.status(created.created() ? HttpStatus.CREATED : HttpStatus.OK).body(created.job());
    }

    @GetMapping("/api/exports")
    @PreAuthorize("hasAuthority('exports:run')")
    @Operation(summary = "List the exports of the current entity, newest first")
    public PageResponse<ExportJob> list(
            @RequestParam(name = "page", defaultValue = "0") @Min(0) int page,
            @RequestParam(name = "size", defaultValue = "20") @Min(1) @Max(100) int size) {
        return exports.list(entities.requireEntityId(), page, size);
    }

    @GetMapping("/api/exports/{id}")
    @PreAuthorize("hasAuthority('exports:run')")
    @Operation(summary = "One export with its tie-out",
            description = "The content downloads through GET /api/documents/{documentId}/content. 404 export_not_found.")
    public ExportJob get(@PathVariable("id") UUID id) {
        return exports.require(entities.requireEntityId(), id);
    }

    @GetMapping("/api/journal-feed")
    @PreAuthorize("hasAuthority('exports:run')")
    @Operation(summary = "Cursor-based journal feed of the current entity, in posting order",
            description = """
                    Journals with their lines (exportable accounts) in (created_at, id) order; pass nextCursor back \
                    as cursor. Finance-ops mode leaves out bank-side journals and the opening balances, like the \
                    exports. 400 invalid_cursor, 404 period_not_found.""")
    public CursorPage<JournalFeedEntry> feed(
            @RequestParam(name = "cursor", required = false) @Size(max = 200) String cursor,
            @RequestParam(name = "period", required = false) @Pattern(regexp = ReportingApiDocs.PERIOD_PATTERN)
            String period,
            @RequestParam(name = "limit", defaultValue = "100") @Min(1) @Max(500) int limit) {
        return exports.feed(entities.requireEntityId(), cursor, period, limit);
    }
}
