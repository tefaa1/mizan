package app.mizan.ledger;

import java.util.EnumSet;
import java.util.Set;

/**
 * Status of a fiscal period (PRODUCT 4.6; docs/spec/ledger.md 6.1).
 *
 * <pre>
 * OPEN        -> SOFT_CLOSED  close started (R2b); system events go late, ADJUSTMENT journals still post
 * OPEN        -> CLOSED       the OPENING period when the go-live journal posts (system, kind OPENING only)
 * SOFT_CLOSED -> CLOSED       close finished: every journal numbered, balances frozen
 * CLOSED      -> REOPENED     owner-approved; only the latest CLOSED period of the entity
 * REOPENED    -> CLOSED       closed again; frozen balances recomputed
 * </pre>
 * The database refuses postings into CLOSED periods (MZ001), and into SOFT_CLOSED periods except ADJUSTMENT journals.
 */
public enum PeriodStatus {
    OPEN,
    SOFT_CLOSED,
    CLOSED,
    REOPENED;

    /** The states this state may move to (guards such as "OPENING only" are checked by the service). */
    public Set<PeriodStatus> next() {
        return switch (this) {
            case OPEN -> EnumSet.of(SOFT_CLOSED, CLOSED);
            case SOFT_CLOSED -> EnumSet.of(CLOSED);
            case CLOSED -> EnumSet.of(REOPENED);
            case REOPENED -> EnumSet.of(CLOSED);
        };
    }

    public boolean canMoveTo(PeriodStatus target) {
        return next().contains(target);
    }

    /** True when business-event journals may be booked into a period in this state (OPEN or REOPENED). */
    public boolean acceptsEventPostings() {
        return this == OPEN || this == REOPENED;
    }
}
