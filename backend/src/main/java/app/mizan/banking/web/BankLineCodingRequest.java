package app.mizan.banking.web;

import java.util.List;
import java.util.UUID;

/**
 * Body of {@code POST /api/bank-lines/{id}/coding} (r2a 6.6 K2): {@code category} CODED (default; {@code lines}),
 * CARD_SETTLEMENT ({@code cardMoneyAccountId}) or CASH_WITHDRAWAL ({@code cashMoneyAccountId}).
 */
public record BankLineCodingRequest(
        String category,
        List<BankLineCodingLine> lines,
        UUID cardMoneyAccountId,
        UUID cashMoneyAccountId,
        String note,
        UUID partyId) {
}
