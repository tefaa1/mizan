package app.mizan.banking.web;

import app.mizan.banking.internal.ReconciliationService;
import app.mizan.platform.entity.EntityContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The bank reconciliation statement (screen 13). */
@RestController
@Tag(name = BankingApi.TAG, description = BankingApi.TAG_DESCRIPTION)
public class ReconciliationController {

    private final EntityContext entity;
    private final ReconciliationService reconciliation;

    public ReconciliationController(EntityContext entity, ReconciliationService reconciliation) {
        this.entity = entity;
        this.reconciliation = reconciliation;
    }

    @GetMapping("/api/reconciliation-statement")
    @PreAuthorize("hasAuthority('banking:read')")
    @Operation(summary = "Bank balance against book balance of a money account at a date, with the outstanding items",
            description = """
                    asOf defaults to the end of the last processed statement, else the business date \
                    (AppClock.today()). unexplainedDifferenceMinor = bank - bankNotInBook + bookNotInBank - book; \
                    zero is the close check. 404 not_found for an account of another entity; 422 \
                    as_of_before_opening when asOf is before the account's opening date.""")
    public ReconciliationStatementDto statement(
            @RequestParam(name = "moneyAccountId") UUID moneyAccountId,
            @RequestParam(name = "asOf", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf) {
        return reconciliation.statement(entity.requireEntityId(), moneyAccountId, asOf);
    }
}
