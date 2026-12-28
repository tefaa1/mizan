package app.mizan.ledger.web;

/** The go-live tie-out checks (PRODUCT 4.5 step 5; docs/spec/ledger.md 8.5). */
public enum TieOutKind {
    /** The opening trial balance file balances (debits = credits). Blocking. */
    TRIAL_BALANCE_BALANCED,
    /** Every trial-balance account code exists in the chart and is postable. Blocking. */
    ACCOUNT_IN_CHART,
    /** A control account's imported open items sum to its trial-balance line. Blocking. */
    CONTROL_ACCOUNT_ITEMS,
    /** A money account's book balance equals its opening balance and its first statement after cut-over. Blocking. */
    MONEY_ACCOUNT_BALANCE,
    /** Every open-item key is well formed, unique per account and on a control account. Blocking. */
    ITEM_KEYS_VALID,
    /** SHIPMENT items name AWBs commerce knows (reference-only orders); unknown AWBs are listed. Warning only. */
    SHIPMENT_KNOWN
}
