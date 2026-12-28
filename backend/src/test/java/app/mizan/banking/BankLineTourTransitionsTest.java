package app.mizan.banking;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Every bank-line transition of the R1 tour (PRODUCT 4, docs/spec/banking.md 4.1) replayed on {@link BankLineState}:
 * the categorized lines, the engine's auto-approved lines, the ambiguous line resolved by a maker, the leftover
 * proposed by the analyst and approved by the finance manager, the reversal and its re-proposal; and the moves the
 * tour must never make.
 */
class BankLineTourTransitionsTest {

    record Step(BankLineState from, BankLineState to, String why) {
    }

    static final List<Step> TOUR = List.of(
            new Step(BankLineState.UNMATCHED, BankLineState.CATEGORIZED, "lines 2, 3, 4, 10 by ACTIVE rules"),
            new Step(BankLineState.UNMATCHED, BankLineState.PROPOSED, "lines 1, 5, 6, 8 proposed by the engine"),
            new Step(BankLineState.PROPOSED, BankLineState.MATCHED, "auto-approved below the MATCH ceiling"),
            new Step(BankLineState.UNMATCHED, BankLineState.PROPOSED, "line 7 held by its ambiguous group"),
            new Step(BankLineState.PROPOSED, BankLineState.PROPOSED, "line 7 moves to the maker's resolution"),
            new Step(BankLineState.UNMATCHED, BankLineState.PROPOSED, "line 9 proposed by the analyst"),
            new Step(BankLineState.PROPOSED, BankLineState.MATCHED, "line 9 approved by the finance manager"),
            new Step(BankLineState.MATCHED, BankLineState.UNMATCHED, "line 8 reversed"),
            new Step(BankLineState.UNMATCHED, BankLineState.PROPOSED, "line 8 proposed again"),
            new Step(BankLineState.PROPOSED, BankLineState.UNMATCHED, "a rejected proposal frees its line"),
            new Step(BankLineState.MATCHED, BankLineState.RECONCILED, "the period closes"));

    @Test
    void everyTourTransitionIsAllowed() {
        for (Step step : TOUR) {
            boolean allowed = step.from() == step.to() || step.from().canMoveTo(step.to());
            assertThat(allowed).as(step.why()).isTrue();
        }
    }

    @Test
    void theTourNeverSkipsApprovalOrUndoesACategory() {
        assertThat(BankLineState.UNMATCHED.canMoveTo(BankLineState.MATCHED)).isFalse();
        assertThat(BankLineState.CATEGORIZED.canMoveTo(BankLineState.UNMATCHED)).isFalse();
        assertThat(BankLineState.RECONCILED.canMoveTo(BankLineState.UNMATCHED)).isFalse();
        assertThat(BankLineState.CATEGORIZED.canMoveTo(BankLineState.PROPOSED)).isFalse();
        assertThat(BankLineState.PROPOSED.canMoveTo(BankLineState.CATEGORIZED)).isFalse();
    }
}
