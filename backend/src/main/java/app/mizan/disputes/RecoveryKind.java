package app.mizan.disputes;

/** How money came back on a claim ({@code disputes.recovery.kind}, PRODUCT 4.3 step 6, {@link ClaimRecovered#kind()}). */
public enum RecoveryKind {

    /** A courier credit note (number, date, net, VAT); auto-allocated only when it equals the outstanding accepted total. */
    CREDIT_NOTE,

    /** An ADJUSTMENT line of a later statement that references the claim. */
    STATEMENT_ADJUSTMENT,

    /** A bank transfer from the provider. */
    BANK_TRANSFER,

    /** A compensation citing no lines, allocated by largest remainder after a LUMP_SUM_ALLOCATION approval. */
    LUMP_SUM
}
