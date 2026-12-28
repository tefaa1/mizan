package app.mizan.postingrules.internal.ast;

import java.util.List;
import java.util.Objects;

/** A signed amount in minor units (+ = debit). */
public sealed interface AmountExpr {

    /** A payload member (an integral JSON number; null counts as 0, a missing member is an error). */
    record PathAmount(Path path) implements AmountExpr {

        public PathAmount {
            Objects.requireNonNull(path, "path");
        }
    }

    record ConstAmount(long value) implements AmountExpr {
    }

    record Neg(AmountExpr of) implements AmountExpr {

        public Neg {
            Objects.requireNonNull(of, "of");
        }
    }

    record Add(List<AmountExpr> terms) implements AmountExpr {

        public Add {
            terms = List.copyOf(terms);
        }
    }

    /** The sum of {@code of} over the elements of {@code over} ({@link ForEach}). */
    record Sum(ForEach over, AmountExpr of) implements AmountExpr {

        public Sum {
            Objects.requireNonNull(over, "over");
            Objects.requireNonNull(of, "of");
        }
    }

    /** R2b: + amount for side DEBIT, - amount for CREDIT, anything else an evaluation error. */
    record Signed(AmountExpr amount, ValueExpr side) implements AmountExpr {
        public Signed {
            Objects.requireNonNull(amount, "amount");
            Objects.requireNonNull(side, "side");
        }
    }

    /** max(of, 0). */
    record Max0(AmountExpr of) implements AmountExpr {

        public Max0 {
            Objects.requireNonNull(of, "of");
        }
    }

    /** min(of, 0). */
    record Min0(AmountExpr of) implements AmountExpr {

        public Min0 {
            Objects.requireNonNull(of, "of");
        }
    }
}
