package app.mizan.ledger.web;

import app.mizan.ledger.BusinessEventStatus;
import app.mizan.platform.entity.EntityContext;
import app.mizan.platform.web.CursorPage;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Business events (the posting inbox). docs/spec/ledger.md 13. */
@RestController
@Tag(name = LedgerWeb.TAG, description = LedgerWeb.TAG_DESCRIPTION)
public class BusinessEventsController {

    private final JdbcClient jdbc;
    private final EntityContext entities;

    BusinessEventsController(JdbcClient jdbc, EntityContext entities) {
        this.jdbc = jdbc;
        this.entities = entities;
    }

    @GetMapping("/api/business-events")
    @PreAuthorize("hasAuthority('ledger:read')")
    @Operation(summary = "List business events of the current entity, newest first (cursor paging)",
            description = "q matches the event key; journalId is the event's live journal (null: nothing posted).")
    @Transactional(readOnly = true)
    public CursorPage<BusinessEventDto> list(
            @RequestParam(name = "status", required = false) BusinessEventStatus status,
            @RequestParam(name = "eventType", required = false) @Pattern(regexp = "^[A-Z][A-Za-z0-9]{1,63}$")
            String eventType,
            @RequestParam(name = "sourceModule", required = false) @Size(max = 40) String sourceModule,
            @RequestParam(name = "sourceId", required = false) UUID sourceId,
            @RequestParam(name = "q", required = false) @Size(max = 200) String q,
            @RequestParam(name = "cursor", required = false) @Size(max = 200) String cursor,
            @RequestParam(name = "limit", defaultValue = LedgerWeb.DEFAULT_LIMIT) @Min(1) @Max(LedgerWeb.MAX_LIMIT)
            int limit) {
        UUID entity = entities.requireEntityId();
        OffsetDateTime afterTs = null;
        UUID afterId = null;
        if (cursor != null) {
            List<String> parts = LedgerCursors.decode(cursor, 2);
            try {
                afterTs = OffsetDateTime.parse(parts.get(0));
                afterId = UUID.fromString(parts.get(1));
            } catch (RuntimeException e) {
                throw LedgerCursors.invalid();
            }
        }
        String query = q == null || q.isBlank() ? null : q.strip();
        List<BusinessEventDto> rows = jdbc.sql("""
                        select e.id, e.event_type, e.event_key, e.document_date, e.source_module, e.source_type,
                               e.source_id, e.status, e.attempts, e.last_error, e.created_at, e.posted_at,
                               (select j.id from ledger.journal j where j.business_event_id = e.id
                                order by j.generation desc limit 1) as journal_id
                        from ledger.business_event e
                        where e.entity_id = :entity
                          and (cast(:status as text) is null or e.status = cast(:status as text))
                          and (cast(:type as text) is null or e.event_type = cast(:type as text))
                          and (cast(:module as text) is null or e.source_module = cast(:module as text))
                          and (cast(:source as uuid) is null or e.source_id = cast(:source as uuid))
                          and (cast(:q as text) is null or strpos(lower(e.event_key), lower(cast(:q as text))) > 0)
                          and (cast(:afterTs as timestamptz) is null
                               or (e.created_at, e.id) < (cast(:afterTs as timestamptz), cast(:afterId as uuid)))
                        order by e.created_at desc, e.id desc
                        limit :limit
                        """)
                .param("entity", entity).param("status", status == null ? null : status.name())
                .param("type", eventType).param("module", sourceModule).param("source", sourceId)
                .param("q", query).param("afterTs", afterTs).param("afterId", afterId).param("limit", limit + 1)
                .query((rs, n) -> {
                    OffsetDateTime posted = rs.getObject("posted_at", OffsetDateTime.class);
                    return new BusinessEventDto(rs.getObject("id", UUID.class), rs.getString("event_type"),
                            rs.getString("event_key"), rs.getObject("document_date", LocalDate.class),
                            rs.getString("source_module"), rs.getString("source_type"),
                            rs.getObject("source_id", UUID.class), BusinessEventStatus.valueOf(rs.getString("status")),
                            rs.getInt("attempts"), rs.getString("last_error"), rs.getObject("journal_id", UUID.class),
                            rs.getObject("created_at", OffsetDateTime.class).toInstant(),
                            posted == null ? null : posted.toInstant());
                })
                .list();
        if (rows.size() <= limit) {
            return CursorPage.last(rows);
        }
        BusinessEventDto last = rows.get(limit - 1);
        return CursorPage.of(rows.subList(0, limit),
                LedgerCursors.encode(last.createdAt().atOffset(java.time.ZoneOffset.UTC), last.id()));
    }
}
