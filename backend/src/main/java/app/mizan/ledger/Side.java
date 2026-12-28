package app.mizan.ledger;

/**
 * Debit or credit. Signed amounts in the ledger are + = debit, - = credit; an account's normal side is the side that
 * increases it, an open item's side the direction of its first movement.
 */
public enum Side {
    DEBIT,
    CREDIT;

    /** +1 for DEBIT, -1 for CREDIT. */
    public int sign() {
        return this == DEBIT ? 1 : -1;
    }

    /** The side of a signed amount (zero counts as DEBIT). */
    public static Side of(long signedAmount) {
        return signedAmount < 0 ? CREDIT : DEBIT;
    }

    public Side opposite() {
        return this == DEBIT ? CREDIT : DEBIT;
    }
}
