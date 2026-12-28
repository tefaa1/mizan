package app.mizan.banking.matching;

import app.mizan.banking.MatchStrategyKind;

/**
 * One way of finding a match for a bank line (docs/spec/banking.md 7.3). Pure Java over the in-memory pool: no SQL, so
 * every strategy can be compared with brute force in unit tests. The engine runs them in this order: exact reference,
 * normalized reference, amount and date, subset-sum, fee-netted.
 */
public sealed interface MatchStrategy permits PaymentRunReference, ExactReference, NormalizedReference, AmountDate, SubsetSum,
        FeeNetted {

    MatchStrategyKind kind();

    /** The solutions for {@code line} over what is left in {@code pool}; never changes the pool. */
    Outcome solve(LineView line, CandidatePool pool, Budget budget);
}
