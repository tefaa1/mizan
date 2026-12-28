package app.mizan.ledger.web;

import app.mizan.ledger.AccountType;
import app.mizan.ledger.Side;
import app.mizan.platform.entity.EntityContext;
import app.mizan.platform.web.PageResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Chart of accounts (screen 17). docs/spec/ledger.md 13. */
@RestController
@Tag(name = LedgerWeb.TAG, description = LedgerWeb.TAG_DESCRIPTION)
public class AccountsController {

    private final JdbcClient jdbc;
    private final EntityContext entities;

    AccountsController(JdbcClient jdbc, EntityContext entities) {
        this.jdbc = jdbc;
        this.entities = entities;
    }

    @GetMapping("/api/accounts")
    @PreAuthorize("hasAuthority('ledger:read')")
    @Operation(summary = "List the chart of accounts of the current entity by code (page is zero-based)",
            description = "q matches a code prefix or a name (English or Arabic).")
    @Transactional(readOnly = true)
    public PageResponse<LedgerAccountDto> list(
            @RequestParam(name = "q", required = false) @Size(max = 100) String q,
            @RequestParam(name = "type", required = false) AccountType type,
            @RequestParam(name = "postableOnly", defaultValue = "false") boolean postableOnly,
            @RequestParam(name = "includeInactive", defaultValue = "false") boolean includeInactive,
            @RequestParam(name = "page", defaultValue = "0") @Min(0) int page,
            @RequestParam(name = "size", defaultValue = "500") @Min(1) @Max(1000) int size) {
        UUID entity = entities.requireEntityId();
        String where = """
                where a.entity_id = :entity
                  and (cast(:type as text) is null or a.type = cast(:type as text))
                  and (not :postableOnly or a.is_postable)
                  and (:includeInactive or a.is_active)
                  and (cast(:q as text) is null
                       or a.code like cast(:q as text) || '%'
                       or strpos(lower(a.name_en), lower(cast(:q as text))) > 0
                       or strpos(a.name_ar, cast(:q as text)) > 0)
                """;
        String query = q == null || q.isBlank() ? null : q.strip();
        String typeName = type == null ? null : type.name();
        long total = jdbc.sql("select count(*) from ledger.account a " + where)
                .param("entity", entity).param("type", typeName).param("postableOnly", postableOnly)
                .param("includeInactive", includeInactive).param("q", query)
                .query(Long.class).single();
        List<LedgerAccountDto> items = jdbc.sql("""
                        select a.id, a.code, a.system_key, a.name_en, a.name_ar, a.type, a.normal_side, a.is_control,
                               a.parent_id, a.is_postable, a.currency, a.exportable, a.is_active, a.version
                        from ledger.account a
                        """ + where + """
                        order by a.code
                        limit :limit offset :offset
                        """)
                .param("entity", entity).param("type", typeName).param("postableOnly", postableOnly)
                .param("includeInactive", includeInactive).param("q", query)
                .param("limit", size).param("offset", PageResponse.offset(page, size))
                .query((rs, n) -> new LedgerAccountDto(rs.getObject("id", UUID.class), rs.getString("code"),
                        rs.getString("system_key"), rs.getString("name_en"), rs.getString("name_ar"),
                        AccountType.valueOf(rs.getString("type")), Side.valueOf(rs.getString("normal_side")),
                        rs.getBoolean("is_control"), rs.getObject("parent_id", UUID.class),
                        rs.getBoolean("is_postable"), rs.getString("currency"), rs.getBoolean("exportable"),
                        rs.getBoolean("is_active"), rs.getInt("version")))
                .list();
        return PageResponse.of(items, page, size, total);
    }
}
