package app.mizan.platform.audit;

import app.mizan.platform.web.PageResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Tag(name = "Audit", description = "Append-only audit trail of the current workspace")
public class AuditController {

    private final JdbcAuditLog auditLog;
    private final AuditChainer chainer;

    AuditController(JdbcAuditLog auditLog, AuditChainer chainer) {
        this.auditLog = auditLog;
        this.chainer = chainer;
    }

    /** The SPEC path: keyset pages ({@code cursor}/{@code nextCursor}), with the offset members kept. */
    @GetMapping("/api/audit-events")
    @PreAuthorize("hasAuthority('audit:read')")
    @Operation(summary = "List audit events, newest first",
            description = """
                    Keyset paging: pass nextCursor back as cursor for the following events (null on the last page); \
                    400 invalid_cursor for a cursor this list did not issue. Without a cursor, page (zero-based) \
                    selects an offset page as before; total counts every matching event. entityType/entityId filter \
                    by the audited subject.""")
    public AuditEventPage list(
            @RequestParam(name = "entityType", required = false) String entityType,
            @RequestParam(name = "entityId", required = false) String entityId,
            @RequestParam(name = "action", required = false) String action,
            @RequestParam(name = "actorKind", required = false) String actorKind,
            @RequestParam(name = "cursor", required = false) @Size(max = 200) String cursor,
            @RequestParam(name = "page", defaultValue = "0") @Min(0) int page,
            @RequestParam(name = "size", defaultValue = "50") @Min(1) @Max(200) int size) {
        return auditLog.findPage(new AuditFilter(entityType, entityId, action, actorKind), cursor, page, size)
                .withChain(chainer.status());
    }

    /** {@code /api/audit} is the Sanf path, kept as an alias until the web client has moved to the SPEC path. */
    @GetMapping("/api/audit")
    @PreAuthorize("hasAuthority('audit:read')")
    @Operation(summary = "List audit events, newest first (page is zero-based)", deprecated = true,
            description = "Deprecated alias of /api/audit-events with offset pages only.")
    public PageResponse<AuditEventDto> listPages(
            @RequestParam(name = "entityType", required = false) String entityType,
            @RequestParam(name = "entityId", required = false) String entityId,
            @RequestParam(name = "action", required = false) String action,
            @RequestParam(name = "actorKind", required = false) String actorKind,
            @RequestParam(name = "page", defaultValue = "0") @Min(0) int page,
            @RequestParam(name = "size", defaultValue = "50") @Min(1) @Max(200) int size) {
        return auditLog.find(new AuditFilter(entityType, entityId, action, actorKind), page, size);
    }
}
