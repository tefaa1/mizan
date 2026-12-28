package app.mizan.tax.web;

import app.mizan.platform.entity.EntityContext;
import app.mizan.platform.web.PageResponse;
import app.mizan.tax.TaxCodeKind;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Tax codes (read-only in R1; docs/spec/ledger.md 6 and 13). */
@RestController
@Tag(name = "Tax", description = "Effective-dated tax codes with their sources (verify per client)")
public class TaxCodesController {

    private final JdbcClient jdbc;
    private final EntityContext entities;

    TaxCodesController(JdbcClient jdbc, EntityContext entities) {
        this.jdbc = jdbc;
        this.entities = entities;
    }

    @GetMapping("/api/tax-codes")
    @PreAuthorize("hasAuthority('ledger:read')")
    @Operation(summary = "List tax codes, by country pack and code (page is zero-based)",
            description = "countryPack defaults to the current entity's; on keeps the codes effective at that date.")
    @Transactional(readOnly = true)
    public PageResponse<TaxCodeDto> list(
            @RequestParam(name = "countryPack", required = false) @Pattern(regexp = "^(EG|KSA)$") String countryPack,
            @RequestParam(name = "kind", required = false) TaxCodeKind kind,
            @RequestParam(name = "on", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate on,
            @RequestParam(name = "page", defaultValue = "0") @Min(0) int page,
            @RequestParam(name = "size", defaultValue = "100") @Min(1) @Max(500) int size) {
        String pack = countryPack != null ? countryPack : entities.requireEntity().countryPack();
        String where = """
                where t.country_pack = :pack
                  and (cast(:kind as text) is null or t.kind = cast(:kind as text))
                  and (cast(:on as date) is null
                       or (t.effective_from <= cast(:on as date)
                           and (t.effective_to is null or cast(:on as date) <= t.effective_to)))
                """;
        String kindName = kind == null ? null : kind.name();
        long total = jdbc.sql("select count(*) from tax.v_tax_code t " + where)
                .param("pack", pack).param("kind", kindName).param("on", on)
                .query(Long.class).single();
        List<TaxCodeDto> items = jdbc.sql("""
                        select t.id, t.country_pack, t.code, t.name_en, t.name_ar, t.rate_bp, t.kind, t.effective_from,
                               t.effective_to, t.source, t.last_verified, t.verify_note
                        from tax.v_tax_code t
                        """ + where + """
                        order by t.code, t.effective_from
                        limit :limit offset :offset
                        """)
                .param("pack", pack).param("kind", kindName).param("on", on)
                .param("limit", size).param("offset", PageResponse.offset(page, size))
                .query((rs, n) -> new TaxCodeDto(rs.getObject("id", UUID.class), rs.getString("country_pack"),
                        rs.getString("code"), rs.getString("name_en"), rs.getString("name_ar"), rs.getInt("rate_bp"),
                        TaxCodeKind.valueOf(rs.getString("kind")), rs.getObject("effective_from", LocalDate.class),
                        rs.getObject("effective_to", LocalDate.class), rs.getString("source"),
                        rs.getObject("last_verified", LocalDate.class), rs.getString("verify_note")))
                .list();
        return PageResponse.of(items, page, size, total);
    }
}
