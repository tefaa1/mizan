package app.mizan.banking;

/**
 * What a bank rule (or manual coding, R2) says a bank line is when it is not matched to an open item
 * ({@code banking.bank_line.category}); each category posts {@link BankLineCategorized}.
 */
public enum BankLineCategory {
    /** Bank charges and fees: BANK against BANK_CHARGES. */
    BANK_CHARGES,
    /** A transfer between the entity's own accounts: BANK against TRANSFERS_IN_TRANSIT [{@code XFER:{reference}}]. */
    OWN_TRANSFER,
    /** Finance-ops mode only: booked in the system of record, BANK against SOR_CLEARING. */
    SYSTEM_OF_RECORD,
    /** R2a: coded to accounts (Books mode): BANK against the coding lines and their VAT ({@code coding}). */
    CODED,
    /** R2a: the bank pays the company card: BANK against the card account. */
    CARD_SETTLEMENT,
    /** R2a: cash withdrawn into a cash box: BANK against the cash box account. */
    CASH_WITHDRAWAL
}
