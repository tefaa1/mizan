package app.mizan.banking;

/** The two kinds of member of a match group ({@code banking.match_item.side}). */
public enum MatchSide {
    /** A bank line, always with its full amount. */
    BANK_LINE,
    /** An allocation to a ledger open item (account system key + open-item key). */
    OPEN_ITEM
}
