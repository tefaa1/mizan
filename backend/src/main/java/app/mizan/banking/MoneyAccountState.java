package app.mizan.banking;

/** Life cycle of a money account ({@code banking.money_account.state}). */
public enum MoneyAccountState {
    /** Receives statements and takes part in matching. */
    ACTIVE,
    /** Kept for history; statements for it are refused. */
    CLOSED
}
