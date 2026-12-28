package app.mizan.banking.web;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * One allocation of a manual proposal. {@code amountMinor} is signed like the bank amount and never zero; it may not
 * exceed what is still open on the item after other live proposals (409 {@code allocation_exceeds_open_amount}).
 */
public record MatchAllocationRequest(
        @NotBlank @Pattern(regexp = "^[A-Z][A-Z0-9_]*$") @Size(max = 64) String accountKey,
        @NotBlank @Pattern(regexp = "^[A-Z][A-Z0-9_]*:\\S+$") @Size(max = 200) String openItemKey,
        long amountMinor) {
}
