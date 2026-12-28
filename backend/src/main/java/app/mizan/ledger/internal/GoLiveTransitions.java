package app.mizan.ledger.internal;

import app.mizan.platform.entity.GoLiveState;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * The go-live state machine per entity (PRODUCT 4.5; docs/spec/ledger.md 6.4). The state lives on
 * {@code legal_entity.go_live_state} and moves only through {@code LegalEntities.setGoLiveState} (compare-and-set,
 * audited).
 *
 * <pre>
 * NOT_STARTED -> IMPORTED   the OPENING_TB and at least one OPENING_ITEMS statement are published (file job)
 * IMPORTED    -> IMPORTED   a go-live file was replaced (no state change; tie-outs must run again)
 * IMPORTED    -> TIED_OUT   POST /api/go-live/tie-outs: every blocking check passed
 * TIED_OUT    -> IMPORTED   a go-live file was replaced, or a re-run of the tie-outs failed (a pending approval is
 *                           cancelled)
 * TIED_OUT    -> APPROVED   the finance manager approved the GO_LIVE request (GoLiveApproved event submitted)
 * APPROVED    -> POSTED     the posting worker posted the opening journal and closed the OPENING period
 * </pre>
 * A rejected GO_LIVE request leaves the entity TIED_OUT (the accountant fixes the files or submits again).
 */
public final class GoLiveTransitions {

    private static final Map<GoLiveState, EnumSet<GoLiveState>> NEXT = Map.of(
            GoLiveState.NOT_STARTED, EnumSet.of(GoLiveState.IMPORTED),
            GoLiveState.IMPORTED, EnumSet.of(GoLiveState.IMPORTED, GoLiveState.TIED_OUT),
            GoLiveState.TIED_OUT, EnumSet.of(GoLiveState.IMPORTED, GoLiveState.APPROVED),
            GoLiveState.APPROVED, EnumSet.of(GoLiveState.POSTED),
            GoLiveState.POSTED, EnumSet.noneOf(GoLiveState.class));

    private GoLiveTransitions() {
    }

    /** The states {@code from} may move to. */
    public static Set<GoLiveState> next(GoLiveState from) {
        return EnumSet.copyOf(NEXT.get(from));
    }

    public static boolean allowed(GoLiveState from, GoLiveState to) {
        return NEXT.get(from).contains(to);
    }

    /** True while go-live files may still be (re)imported: before the approval. */
    public static boolean acceptsFiles(GoLiveState state) {
        return state == GoLiveState.NOT_STARTED || state == GoLiveState.IMPORTED || state == GoLiveState.TIED_OUT;
    }
}
