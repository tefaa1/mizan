package app.mizan.ledger;

/** How a journal came to be ({@code ledger.journal.kind}). */
public enum JournalKind {
    /** Posted from a business event by a ruleset (the OPENING journal included). */
    RULE,
    /** Mirrors another journal with negated lines ({@code reverses_journal_id}); never reversed itself. */
    REVERSAL,
    /** A manual journal of the finance manager (R2b); the only kind a SOFT_CLOSED period accepts. */
    ADJUSTMENT
}
