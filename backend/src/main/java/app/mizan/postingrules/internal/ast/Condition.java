package app.mizan.postingrules.internal.ast;

import java.util.List;
import java.util.Objects;

/** A condition of a rule or line template. */
public sealed interface Condition {

    /** Numeric comparison operators. */
    enum Op {
        GT,
        LT,
        GE,
        LE
    }

    record Compare(Op op, AmountExpr left, AmountExpr right) implements Condition {

        public Compare {
            Objects.requireNonNull(op, "op");
            Objects.requireNonNull(left, "left");
            Objects.requireNonNull(right, "right");
        }
    }

    /** {@code eq} (negated = false) or {@code ne} (negated = true) on text values. */
    record Equals(ValueExpr left, ValueExpr right, boolean negated) implements Condition {

        public Equals {
            Objects.requireNonNull(left, "left");
            Objects.requireNonNull(right, "right");
        }
    }

    /** The member is present and not null. */
    record Exists(Path path) implements Condition {

        public Exists {
            Objects.requireNonNull(path, "path");
        }
    }

    record In(ValueExpr value, List<String> values) implements Condition {

        public In {
            Objects.requireNonNull(value, "value");
            values = List.copyOf(values);
        }
    }

    record And(List<Condition> all) implements Condition {

        public And {
            all = List.copyOf(all);
        }
    }

    record Or(List<Condition> any) implements Condition {

        public Or {
            any = List.copyOf(any);
        }
    }

    record Not(Condition condition) implements Condition {

        public Not {
            Objects.requireNonNull(condition, "condition");
        }
    }

    /** No condition. */
    record Always() implements Condition {
    }
}
