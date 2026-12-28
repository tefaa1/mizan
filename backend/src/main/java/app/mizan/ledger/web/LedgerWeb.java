package app.mizan.ledger.web;

/** Shared constants of the ledger's REST controllers (OpenAPI tag, page limits). */
final class LedgerWeb {

    static final String TAG = "Ledger";
    static final String TAG_DESCRIPTION = "Chart of accounts, periods, journals, open items, business events, trial "
            + "balance, GL detail, go-live and invariants of the current legal entity (X-Mizan-Entity header, else the "
            + "primary entity)";

    static final String DEFAULT_LIMIT = "50";
    static final int MAX_LIMIT = 200;

    private LedgerWeb() {
    }
}
