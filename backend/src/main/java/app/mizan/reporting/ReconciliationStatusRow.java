package app.mizan.reporting;

/**
 * One row of {@code GROUPING SETS ((source, strategy), (source), ())}: both set for a strategy of a source, strategy
 * null for the source's subtotal, both null for the grand total. Strategy: the match group's strategy
 * (EXACT_REFERENCE, NORMALIZED_REFERENCE, AMOUNT_DATE, SUBSET_SUM, FEE_NETTED, MANUAL, AI_SUGGESTION), BANK_RULE for
 * categorized lines, UNMATCHED for lines in no group. Auto-match rate = autoMatchedCount / lineCount.
 */
public record ReconciliationStatusRow(String source, String sourceName, String strategy, long matchedCount,
        long autoMatchedCount, long lineCount, long matchedMinor, String currency) {
}
