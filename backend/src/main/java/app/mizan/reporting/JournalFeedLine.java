package app.mizan.reporting;

/** A line of a journal in the journal feed (functional currency, debit and credit as positive amounts). */
public record JournalFeedLine(int lineNo, String accountCode, long debitMinor, long creditMinor, String openItemKey) {
}
