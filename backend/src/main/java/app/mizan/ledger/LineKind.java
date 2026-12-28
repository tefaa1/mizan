package app.mizan.ledger;

/**
 * Kind of a journal line ({@code ledger.posting.line_kind}, the posting-rule line kinds of SPEC 5.2). Only the FX kinds
 * may be functional-only (zero transaction amount, non-zero functional amount; PRODUCT 4.7).
 */
public enum LineKind {
    NORMAL,
    REVALUATION,
    REALIZED_FX,
    FX_ROUNDING;

    /** True when a line of this kind may carry a zero transaction amount. */
    public boolean mayBeFunctionalOnly() {
        return this != NORMAL;
    }
}
