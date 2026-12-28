package app.mizan.banking;

import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Payload of {@code BankLineCategorized:{bankLineId}} (SPEC 4.3). Posts the money account's BANK account against
 * BANK_CHARGES, TRANSFERS_IN_TRANSIT [{@code XFER:{reference}}] or SOR_CLEARING, by the sign of {@code amountMinor}.
 *
 * @param bankLineId      the categorized line
 * @param moneyAccountId  its money account
 * @param ledgerAccountId the money account's ledger account (BANK)
 * @param valueDate       the line's value date: the journal's document date
 * @param amountMinor     the line amount, signed (+ = money in)
 * @param currency        the money account's currency (addition to SPEC 4.3)
 * @param category        what the line is
 * @param reference       OWN_TRANSFER: the transfer reference (open item {@code XFER:{reference}}); otherwise the line's
 *                        reference, or null
 */
public record BankLineCategorized(
        UUID bankLineId,
        UUID moneyAccountId,
        UUID ledgerAccountId,
        LocalDate valueDate,
        long amountMinor,
        String currency,
        BankLineCategory category,
        String reference,
        Coding coding,
        UUID cardMoneyAccountId,
        UUID cardLedgerAccountId,
        UUID cashMoneyAccountId,
        UUID cashLedgerAccountId) {

    /** R1 shape (R2 members null). */
    public BankLineCategorized(UUID bankLineId, UUID moneyAccountId, UUID ledgerAccountId, LocalDate valueDate,
            long amountMinor, String currency, BankLineCategory category, String reference) {
        this(bankLineId, moneyAccountId, ledgerAccountId, valueDate, amountMinor, currency, category, reference, null,
                null, null, null, null);
    }

    /**
     * R2a coding of a CODED line (r2a 2.7, 4.2): BANK against each line net and its VAT by treatment, tax key
     * {@code BANKLINE:{bankLineId}}; amounts are positive and sum (net + VAT) to the absolute line amount.
     */
    public record Coding(List<CodingLine> lines, UUID partyId, String note) {
        public Coding {
            lines = List.copyOf(Objects.requireNonNull(lines, "lines"));
        }
    }

    /** One coding line; {@code vatTreatment} RECOVERABLE, PENDING_EVIDENCE, NON_RECOVERABLE or NONE. */
    public record CodingLine(UUID accountId, String accountCode, long netMinor, long vatMinor, String taxCode,
            String vatTreatment, String costCenter) {
    }

    public BankLineCategorized {
        Objects.requireNonNull(bankLineId, "bankLineId");
        Objects.requireNonNull(moneyAccountId, "moneyAccountId");
        Objects.requireNonNull(ledgerAccountId, "ledgerAccountId");
        Objects.requireNonNull(valueDate, "valueDate");
        Objects.requireNonNull(currency, "currency");
        Objects.requireNonNull(category, "category");
        if (amountMinor == 0) {
            throw new IllegalArgumentException("A bank line is never zero");
        }
        if (category == BankLineCategory.OWN_TRANSFER && (reference == null || reference.isBlank())) {
            throw new IllegalArgumentException("An own-account transfer needs its reference");
        }
        if (category == BankLineCategory.CODED && coding == null) {
            throw new IllegalArgumentException("A CODED line needs its coding");
        }
        if (category == BankLineCategory.CARD_SETTLEMENT && (cardMoneyAccountId == null || cardLedgerAccountId == null)) {
            throw new IllegalArgumentException("A card settlement names the card account");
        }
        if (category == BankLineCategory.CASH_WITHDRAWAL && (cashMoneyAccountId == null || cashLedgerAccountId == null)) {
            throw new IllegalArgumentException("A cash withdrawal names the cash box");
        }
    }
}
