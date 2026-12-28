package app.mizan.banking.web;

import app.mizan.banking.BankLineCategory;
import app.mizan.banking.BankLineState;
import java.time.LocalDate;
import java.util.UUID;

/**
 * A bank line in the workbench ({@code GET /api/bank-lines}).
 *
 * @param amountMinor signed: + = credit on the statement (money in)
 * @param matchGroup  the live (PROPOSED or APPROVED) group holding the line, or null
 * @param matchGroupId the id of that group (null when none; same as matchGroup.id, added for clients that only
 *                    need the id)
 * @param aiSuggestion the latest suggestion run's result for the line, or null
 */
public record BankLineDto(
        UUID id,
        UUID moneyAccountId,
        UUID statementId,
        UUID statementLineId,
        int lineNo,
        LocalDate bookingDate,
        LocalDate valueDate,
        long amountMinor,
        String currency,
        String narration,
        String reference,
        String bankReference,
        String transactionCode,
        BankLineState state,
        BankLineCategory category,
        String categoryReference,
        UUID bankRuleId,
        Integer bankRuleVersion,
        MatchGroupSummaryDto matchGroup,
        int version,
        UUID matchGroupId,
        BankLineAiSuggestionDto aiSuggestion) {
}
