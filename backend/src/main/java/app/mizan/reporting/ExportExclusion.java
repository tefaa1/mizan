package app.mizan.reporting;

/**
 * Journals or lines left out of an export: kinds {@code BankLineMatched}, {@code BankMatchReversed},
 * {@code BankLineCategorized}, {@code GoLiveApproved} (Finance-ops mode) and {@code NON_EXPORTABLE_ACCOUNTS}.
 */
public record ExportExclusion(String kind, String label, long journalCount, String reason) {
}
