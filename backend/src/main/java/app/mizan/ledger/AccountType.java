package app.mizan.ledger;

/** Account type ({@code ledger.account.type}); the normal side follows from it except for contra accounts. */
public enum AccountType {
    ASSET(Side.DEBIT),
    LIABILITY(Side.CREDIT),
    EQUITY(Side.CREDIT),
    INCOME(Side.CREDIT),
    EXPENSE(Side.DEBIT);

    private final Side usualSide;

    AccountType(Side usualSide) {
        this.usualSide = usualSide;
    }

    /** The usual normal side of the type (a contra account, e.g. Sales returns, has the other one). */
    public Side usualSide() {
        return usualSide;
    }
}
