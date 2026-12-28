package app.mizan.ledger;

import java.util.EnumSet;
import java.util.Set;

/**
 * Processing state of a business event ({@code ledger.business_event.status}; docs/spec/ledger.md 6.2).
 *
 * <pre>
 * PENDING -> POSTED   the worker wrote its journal (or the ruleset posts nothing for it)
 * PENDING -> FAILED   the rules rejected it or posting failed for a data reason (last_error says why)
 * FAILED  -> PENDING  retried after the cause was fixed (missing period, account or rate; corrected ruleset)
 * POSTED  -> PENDING  repost: the live journal was reversed and generation n+1 is due
 * </pre>
 */
public enum BusinessEventStatus {
    PENDING,
    POSTED,
    FAILED;

    /** The states this state may move to. */
    public Set<BusinessEventStatus> next() {
        return switch (this) {
            case PENDING -> EnumSet.of(POSTED, FAILED);
            case POSTED, FAILED -> EnumSet.of(PENDING);
        };
    }

    public boolean canMoveTo(BusinessEventStatus target) {
        return next().contains(target);
    }
}
