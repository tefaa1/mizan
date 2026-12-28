package app.mizan.banking.web;

import app.mizan.banking.MoneyAccountState;
import app.mizan.banking.internal.BankingReads;
import app.mizan.platform.entity.EntityContext;
import app.mizan.platform.web.PageResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Money accounts of the current entity (screen 12). Creating and editing accounts is R2 (seed builder in R1). */
@RestController
@Tag(name = BankingApi.TAG, description = BankingApi.TAG_DESCRIPTION)
public class MoneyAccountController {

    private final EntityContext entity;
    private final BankingReads reads;

    public MoneyAccountController(EntityContext entity, BankingReads reads) {
        this.entity = entity;
        this.reads = reads;
    }

    @GetMapping("/api/money-accounts")
    @PreAuthorize("hasAuthority('banking:read')")
    @Operation(summary = "List the entity's money accounts with statement position and line counts (page is zero-based)",
            description = "Ordered by code. state filters ACTIVE or CLOSED accounts (default: all).")
    public PageResponse<MoneyAccountDto> list(
            @RequestParam(name = "state", required = false) MoneyAccountState state,
            @RequestParam(name = "page", defaultValue = "0") @Min(0) int page,
            @RequestParam(name = "size", defaultValue = "50") @Min(1) @Max(200) int size,
            @RequestParam(name = "include", required = false) String include) {
        return reads.moneyAccounts(entity.requireEntityId(), state, page, size,
                include != null && include.contains("counts"));
    }
}
