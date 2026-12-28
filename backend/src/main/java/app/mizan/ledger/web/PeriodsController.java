package app.mizan.ledger.web;

import app.mizan.ledger.PeriodKind;
import app.mizan.ledger.PeriodStatus;
import app.mizan.platform.entity.EntityContext;
import app.mizan.platform.web.PageResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.sql.ResultSet;
import java.sql.SQLException;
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

/** Fiscal periods (screen 18). docs/spec/ledger.md 13. */
@RestController
@Tag(name = LedgerWeb.TAG, description = LedgerWeb.TAG_DESCRIPTION)
public class PeriodsController {

    private final JdbcClient jdbc;
    private final EntityContext entities;

    PeriodsController(JdbcClient jdbc, EntityContext entities) {
        this.jdbc = jdbc;
        this.entities = entities;
    }

    @GetMapping("/api/periods")
    @PreAuthorize("hasAuthority('ledger:read')")
    @Operation(summary = "List the fiscal periods of the current entity, newest first (page is zero-based)")
    @Transactional(readOnly = true)
    public PageResponse<FiscalPeriodDto> list(
            @RequestParam(name = "status", required = false) PeriodStatus status,
            @RequestParam(name = "page", defaultValue = "0") @Min(0) int page,
            @RequestParam(name = "size", defaultValue = "50") @Min(1) @Max(200) int size) {
        UUID entity = entities.requireEntityId();
        String where = " where p.entity_id = :entity and (cast(:status as text) is null or p.status = cast(:status as text)) ";
        String statusName = status == null ? null : status.name();
        long total = jdbc.sql("select count(*) from ledger.fiscal_period p" + where)
                .param("entity", entity).param("status", statusName).query(Long.class).single();
        List<FiscalPeriodDto> items = jdbc.sql("select p.* from ledger.fiscal_period p" + where
                        + " order by p.start_date desc limit :limit offset :offset")
                .param("entity", entity).param("status", statusName)
                .param("limit", size).param("offset", PageResponse.offset(page, size))
                .query((rs, n) -> period(rs))
                .list();
        return PageResponse.of(items, page, size, total);
    }

    /** Maps a {@code ledger.fiscal_period} row. */
    public static FiscalPeriodDto period(ResultSet rs) throws SQLException {
        OffsetDateTime closedAt = rs.getObject("closed_at", OffsetDateTime.class);
        return new FiscalPeriodDto(rs.getObject("id", UUID.class), rs.getString("code"),
                PeriodKind.valueOf(rs.getString("kind")), rs.getInt("fiscal_year"),
                rs.getObject("start_date", LocalDate.class), rs.getObject("end_date", LocalDate.class),
                PeriodStatus.valueOf(rs.getString("status")), closedAt == null ? null : closedAt.toInstant(),
                rs.getInt("close_count"), rs.getInt("version"));
    }
}
