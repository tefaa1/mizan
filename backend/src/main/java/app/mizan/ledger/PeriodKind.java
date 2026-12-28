package app.mizan.ledger;

/** Kind of a fiscal period: the go-live period before the cut-over, or a calendar month. */
public enum PeriodKind {
    /** The one period before the cut-over date; only the go-live journal posts into it, then it closes. */
    OPENING,
    /** A calendar month, code {@code yyyy-mm}. */
    REGULAR
}
