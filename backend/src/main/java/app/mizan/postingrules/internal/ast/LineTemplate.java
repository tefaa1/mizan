package app.mizan.postingrules.internal.ast;

import app.mizan.ledger.LineKind;
import java.util.Objects;

/**
 * One line template of a rule (docs/spec/ledger.md 12.1). Optional members are null when absent ({@code key} is
 * {@link KeyExpr.NoKey}, {@code when} is {@link Condition.Always}).
 */
public record LineTemplate(ForEach forEach, Condition when, AccountExpr account, AmountExpr amount,
        AmountExpr functionalAmount, ValueExpr currency, KeyExpr key, Overflow overflow, ValueExpr party,
        ValueExpr itemOpenedOn, ValueExpr taxCode, Template memo, LineKind kind, boolean aggregate, TaxTag tax,
        boolean carrying) {

    /** The R2b tax tag {@code {"role": "BASE" | "TAX", "key": KeyText}} (needs taxCode). */
    public record TaxTag(String role, ValueExpr key) {
        public TaxTag {
            Objects.requireNonNull(role, "role");
            Objects.requireNonNull(key, "key");
        }
    }


    /** Where the part of the line that would cross its open item goes. */
    public record Overflow(AccountExpr account, KeyExpr key) {

        public Overflow {
            Objects.requireNonNull(account, "account");
            Objects.requireNonNull(key, "key");
        }
    }

    public LineTemplate {
        Objects.requireNonNull(when, "when");
        Objects.requireNonNull(account, "account");
        Objects.requireNonNull(amount, "amount");
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(kind, "kind");
    }
}
