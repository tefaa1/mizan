package app.mizan.ledger.web;

import app.mizan.platform.tenancy.TenantContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Invariant report (Proof page, tour step 14). docs/spec/ledger.md 10.4. */
@RestController
@Tag(name = LedgerWeb.TAG, description = LedgerWeb.TAG_DESCRIPTION)
public class InvariantsController {

    private final JdbcClient jdbc;

    InvariantsController(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping("/api/invariants")
    @PreAuthorize("hasAuthority('ledger:read')")
    @Operation(summary = "The ledger invariant checks of the current tenant with their violation counts "
            + "(null = the check's source is not installed)")
    @Transactional(readOnly = true)
    public List<InvariantCheckDto> list() {
        UUID tenant = TenantContext.require();
        return jdbc.sql("""
                        select r.check_id, r.description, r.violations
                        from ledger.fn_invariant_report() r
                        where r.tenant_id = :tenant
                        """)
                .param("tenant", tenant)
                .query((rs, n) -> new InvariantCheckDto(rs.getString("check_id"), rs.getString("description"),
                        (Long) rs.getObject("violations")))
                .list();
    }
}
