package app.mizan.banking;

/** Which bank lines a rule looks at ({@code banking.bank_rule.direction}). */
public enum RuleDirection {
    /** Credits (amount > 0). */
    IN,
    /** Debits (amount < 0). */
    OUT,
    /** Both. */
    ANY;

    /** True when a line of {@code amountMinor} (signed, non-zero) goes this way. */
    public boolean accepts(long amountMinor) {
        return switch (this) {
            case IN -> amountMinor > 0;
            case OUT -> amountMinor < 0;
            case ANY -> amountMinor != 0;
        };
    }
}
