package app.mizan.banking;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** One version of a bank rule ({@code banking.bank_rule}). */
public record BankRuleView(
        UUID id,
        UUID entityId,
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
        int version,
        tools.jackson.databind.JsonNode coding) {

    /** R1 shape (no coding). */
    public BankRuleView(UUID id, UUID entityId, String code, int ruleVersion, String name, BankRuleState state,
            int priority, UUID moneyAccountId, RuleDirection direction, List<String> narrationAny,
            String referencePrefix, Long amountMinMinor, Long amountMaxMinor, BankLineCategory category,
            String transferReferencePrefix, UUID createdBy, Instant createdAt, UUID activatedBy, Instant activatedAt,
            Instant supersededAt, int version) {
        this(id, entityId, code, ruleVersion, name, state, priority, moneyAccountId, direction, narrationAny,
                referencePrefix, amountMinMinor, amountMaxMinor, category, transferReferencePrefix, createdBy, createdAt,
                activatedBy, activatedAt, supersededAt, version, null);
    }

    public BankRuleView {
        narrationAny = narrationAny == null ? List.of() : List.copyOf(narrationAny);
    }
}
