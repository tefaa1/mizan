package app.mizan.banking.web;

import app.mizan.banking.BankLineCategory;
import app.mizan.banking.BankRuleState;
import app.mizan.banking.RuleDirection;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * One version of a bank rule ({@code GET /api/bank-rules}). {@code version} is the optimistic-concurrency version
 * (If-Match of activate), {@code ruleVersion} the rule's own version number.
 */
public record BankRuleDto(
        UUID id,
        String code,
        int ruleVersion,
        String name,
        BankRuleState state,
        int priority,
        UUID moneyAccountId,
        RuleDirection direction,
        List<String> narrationAny,
        String referencePrefix,
        Long amountMinMinor,
        Long amountMaxMinor,
        BankLineCategory category,
        String transferReferencePrefix,
        UUID createdBy,
        Instant createdAt,
        UUID activatedBy,
        Instant activatedAt,
        Instant supersededAt,
        long categorizedLines,
        int version) {
}
