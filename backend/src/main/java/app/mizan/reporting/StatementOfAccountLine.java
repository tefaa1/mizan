package app.mizan.reporting;

import java.time.LocalDate;
import java.util.UUID;

/**
 * One movement (journal) of a statement of account. {@code documentType}: OPENING, DELIVERY, REFUSAL_FEE,
 * CASH_COLLECTION, EXCHANGE, RETURN_PICKUP, REMITTANCE, REMITTANCE_REVISION, BANK_RECEIPT, BANK_PAYMENT,
 * BANK_REVERSAL, CLAIM_RECOVERY, WRITE_OFF, OTHER. {@code balanceMinor} is the running balance after the line
 * (+ = the courier owes the merchant).
 */
public record StatementOfAccountLine(LocalDate date, String documentType, String documentTypeLabelEn,
        String documentTypeLabelAr, String documentRef, String description, UUID journalId, String journalNumber,
        String openItemKey, long debitMinor, long creditMinor, long balanceMinor) {
}
