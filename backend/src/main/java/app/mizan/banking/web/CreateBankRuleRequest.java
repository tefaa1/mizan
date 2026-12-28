package app.mizan.banking.web;

import app.mizan.banking.BankLineCategory;
import app.mizan.banking.RuleDirection;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;

/**
 * A new DRAFT bank rule, or a new version of an existing code ({@code POST /api/bank-rules}). At least one condition
 * (narrationAny or referencePrefix) is required; transferReferencePrefix is required for OWN_TRANSFER and only there
 * (422 {@code invalid_bank_rule} otherwise).
 *
 * @param priority     lower runs first; default 100
 * @param narrationAny tokens, any of which must occur in the normalized narration (normalized on save)
 */
public record CreateBankRuleRequest(
        @NotBlank @Pattern(regexp = "^[A-Z0-9][A-Z0-9_-]{0,47}$") String code,
        @NotBlank @Size(max = 120) String name,
        @Min(0) @Max(10000) Integer priority,
        UUID moneyAccountId,
        @NotNull RuleDirection direction,
        @Size(max = 20) List<@NotBlank @Size(max = 60) String> narrationAny,
        @Size(min = 1, max = 40) String referencePrefix,
        @PositiveOrZero Long amountMinMinor,
        @PositiveOrZero Long amountMaxMinor,
        @NotNull BankLineCategory category,
        @Size(min = 1, max = 40) String transferReferencePrefix) {
}
