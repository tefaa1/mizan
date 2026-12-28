package app.mizan.disputes.web;

import app.mizan.disputes.RecoveryKind;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Records a recovery on a claim (PRODUCT 4.3 step 6). Amounts are minor units of {@code currency}, which must be the
 * claim's; {@code amountMinor} must equal {@code netMinor + vatMinor}.
 *
 * <p>Allocation: without {@code allocations}, a CREDIT_NOTE, STATEMENT_ADJUSTMENT or BANK_TRANSFER is allocated
 * automatically only when its amount equals the outstanding accepted total of the claim (each accepted line gets its
 * outstanding amount); otherwise the request is refused with 409 {@code allocation_required} and the client sends the
 * allocations explicitly. A LUMP_SUM never takes {@code allocations}: disputes proposes a largest-remainder allocation
 * and opens a LUMP_SUM_ALLOCATION approval.
 *
 * @param documentNumber       the provider document's number or reference (no spaces; part of an open-item key)
 * @param documentDate         date of the provider document (the posting's document date)
 * @param attachmentDocumentId an uploaded copy of the document (e.g. the credit note PDF), if any
 * @param receivableKey        open-item key to debit instead of the default, built by the ledger's {@code OpenItemKeys}:
 *                             {@code REMIT:{providerCode}:CN-{number}} for credit notes ({@code creditNote}),
 *                             {@code REMIT:{providerCode}:CLAIM-{claimNumber}} otherwise ({@code claimRecovery})
 * @param statementId          STATEMENT_ADJUSTMENT: the intake statement carrying the adjustment
 * @param statementLineId      STATEMENT_ADJUSTMENT: its ADJUSTMENT line
 * @param allocations          explicit allocations (not for LUMP_SUM); their total may be below the amount
 */
public record RecordRecoveryRequest(
        @NotNull RecoveryKind kind,
        @NotBlank @Pattern(regexp = "[A-Za-z0-9][A-Za-z0-9._/-]{0,63}") String documentNumber,
        @NotNull LocalDate documentDate,
        @NotNull @PositiveOrZero Long netMinor,
        @NotNull @PositiveOrZero Long vatMinor,
        @NotNull @Positive Long amountMinor,
        @NotNull @Pattern(regexp = "[A-Z]{3}") String currency,
        UUID attachmentDocumentId,
        @Size(max = 200) @Pattern(regexp = "[A-Z][A-Z0-9_]*:\\S+") String receivableKey,
        UUID statementId,
        UUID statementLineId,
        @Size(max = 200) List<@Valid @NotNull AllocationInput> allocations,
        @Size(max = 2000) String note) {

    /** An explicit allocation: amount (VAT included) applied to one line of the claim. */
    public record AllocationInput(@NotNull UUID exceptionId, @NotNull @Positive Long amountMinor) {
    }
}
