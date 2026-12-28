package app.mizan.settlement.web;

import app.mizan.platform.entity.EntityContext;
import app.mizan.settlement.internal.FootingDecisions;
import app.mizan.settlement.internal.SettlementQueries;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The settlement of a REMITTANCE or WALLET statement (SPEC 5.5): per-line results and the finance manager's footing
 * decision. Behaviour: {@code docs/spec/settlement.md} section 7.
 */
@RestController
@Tag(name = "Settlement", description = "Providers, contracts and the line-by-line settlement of remittance statements")
public class StatementSettlementController {

    private final SettlementQueries queries;
    private final FootingDecisions decisions;
    private final EntityContext entityContext;

    StatementSettlementController(SettlementQueries queries, FootingDecisions decisions, EntityContext entityContext) {
        this.queries = queries;
        this.decisions = decisions;
        this.entityContext = entityContext;
    }

    @GetMapping("/api/statements/{id}/settlement")
    @PreAuthorize(SettlementPermissions.HAS_SETTLEMENT_READ)
    @Operation(summary = "Per-line settlement results of a statement (keyset pages by line number)",
            description = "Header (status, footing, totals over all lines) plus one page of lines: match method, "
                    + "charged against expected fees, expected COD, variance and exceptions. cursor is the opaque "
                    + "nextCursor of the previous page; onlyExceptions keeps lines with at least one exception. 404 "
                    + "not_found for statements that are not REMITTANCE or WALLET.")
    public StatementSettlementResponse getStatementSettlement(
            @PathVariable("id") UUID id,
            @RequestParam(name = "cursor", required = false) String cursor,
            @RequestParam(name = "size", defaultValue = "100") @Min(1) @Max(500) int size,
            @RequestParam(name = "onlyExceptions", defaultValue = "false") boolean onlyExceptions) {
        return queries.settlement(entityContext.requireEntityId(), id, cursor, size, onlyExceptions);
    }

    @PostMapping("/api/statements/{id}/footing-decision")
    @PreAuthorize(SettlementPermissions.HAS_STATEMENTS_DECIDE_FOOTING)
    @Operation(summary = "Decide on a statement that does not foot",
            description = "ACCEPT_LINES posts the HELD lines (RemittanceVerified) and moves the statement "
                    + "DOES_NOT_FOOT -> MATCHED -> POSTED; AWAIT_REISSUE keeps it held for a revision. 409 "
                    + "statement_not_held unless the statement's lines are HELD; 409 segregation_of_duties when the "
                    + "decider uploaded the file. Audited as settlement.footing_decided.")
    public FootingDecisionResponse decideFooting(
            @PathVariable("id") UUID id,
            @Valid @RequestBody FootingDecisionRequest request) {
        return decisions.decide(entityContext.requireEntityId(), id, request.decision(), request.reason());
    }
}
