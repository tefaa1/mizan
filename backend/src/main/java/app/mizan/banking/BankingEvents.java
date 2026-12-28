package app.mizan.banking;

import java.util.UUID;

/**
 * The business events banking submits through {@code ledger.BusinessEvents.submit} (SPEC 4.3): event types, event keys
 * (unique per tenant, so a retry is a no-op) and the source columns of {@code BusinessEventDraft}. Payloads:
 * {@link BankLineMatched}, {@link BankMatchReversed}, {@link BankLineCategorized}.
 */
public final class BankingEvents {

    /** {@code BusinessEventDraft.sourceModule}. */
    public static final String SOURCE_MODULE = "banking";

    /** {@code BusinessEventDraft.sourceType} of the match events. */
    public static final String SOURCE_MATCH_GROUP = "match_group";

    /** {@code BusinessEventDraft.sourceType} of the categorization event. */
    public static final String SOURCE_BANK_LINE = "bank_line";

    /** An approved match: clears the allocated open items against the money account's BANK account. */
    public static final String BANK_LINE_MATCHED = "BankLineMatched";

    /** A reversed match: the ledger reverses the BankLineMatched journal (generation rules). */
    public static final String BANK_MATCH_REVERSED = "BankMatchReversed";

    /** A categorized bank line: bank charges, own-account transfer or system of record. */
    public static final String BANK_LINE_CATEGORIZED = "BankLineCategorized";

    private BankingEvents() {
    }

    /** {@code BankLineMatched:{matchGroupId}}. */
    public static String bankLineMatchedKey(UUID matchGroupId) {
        return BANK_LINE_MATCHED + ":" + matchGroupId;
    }

    /** {@code BankMatchReversed:{matchGroupId}}. */
    public static String bankMatchReversedKey(UUID matchGroupId) {
        return BANK_MATCH_REVERSED + ":" + matchGroupId;
    }

    /** {@code BankLineCategorized:{bankLineId}}. */
    public static String bankLineCategorizedKey(UUID bankLineId) {
        return BANK_LINE_CATEGORIZED + ":" + bankLineId;
    }
}
