package app.mizan.banking;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * A bank rule version to create as DRAFT. A new code starts at version 1; an existing code gets the next version.
 *
 * @param code                    {@code ^[A-Z0-9][A-Z0-9_-]{0,47}$}
 * @param priority                lower runs first (0-10000)
 * @param moneyAccountId          one account, or null for every account of the entity
 * @param narrationAny            tokens; stored normalized ({@code ArabicText.normalizeForMatch}); any of them must occur
 * @param referencePrefix         the reference (or a narration token) starts with it; null = no reference condition
 * @param amountMinMinor          lower bound of the absolute amount, or null
 * @param amountMaxMinor          upper bound of the absolute amount, or null
 * @param transferReferencePrefix OWN_TRANSFER only (required there): prefix of the transfer reference token
 */
public record NewBankRule(
        UUID entityId,
        String code,
        String name,
        int priority,
        UUID moneyAccountId,
        RuleDirection direction,
        List<String> narrationAny,
        String referencePrefix,
        Long amountMinMinor,
        Long amountMaxMinor,
        BankLineCategory category,
        String transferReferencePrefix,
        tools.jackson.databind.JsonNode coding) {

    /** R1 shape (no coding). */
    public NewBankRule(UUID entityId, String code, String name, int priority, UUID moneyAccountId,
            RuleDirection direction, List<String> narrationAny, String referencePrefix, Long amountMinMinor,
            Long amountMaxMinor, BankLineCategory category, String transferReferencePrefix) {
        this(entityId, code, name, priority, moneyAccountId, direction, narrationAny, referencePrefix, amountMinMinor,
                amountMaxMinor, category, transferReferencePrefix, null);
    }

    public NewBankRule {
        Objects.requireNonNull(entityId, "entityId");
        Objects.requireNonNull(code, "code");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(direction, "direction");
        Objects.requireNonNull(category, "category");
        narrationAny = narrationAny == null ? List.of() : List.copyOf(narrationAny);
        if (narrationAny.isEmpty() && referencePrefix == null) {
            throw new IllegalArgumentException("A bank rule needs a narration token or a reference prefix");
        }
        if ((category == BankLineCategory.OWN_TRANSFER) != (transferReferencePrefix != null)) {
            throw new IllegalArgumentException("transferReferencePrefix is required for OWN_TRANSFER and only there");
        }
    }
}
