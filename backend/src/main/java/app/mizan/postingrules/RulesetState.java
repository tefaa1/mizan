package app.mizan.postingrules;

import java.util.EnumSet;
import java.util.Set;

/**
 * Lifecycle of a ruleset version ({@code posting.posting_ruleset.state}; PRODUCT 3 module 2, docs/spec/ledger.md 6.5).
 * The machine exists in code from R1; the editor and simulation that drive it arrive in R2b. SYSTEM rulesets are
 * installed ACTIVE and never leave ACTIVE except to SUPERSEDED.
 *
 * <pre>
 * DRAFT      -> SIMULATED   simulation ran (trial-balance diff stored)
 * SIMULATED  -> DRAFT       edited after the simulation
 * SIMULATED  -> PROPOSED    the finance manager proposes the activation (opens an approval)
 * PROPOSED   -> ACTIVE      the owner approved; effective_from set, the previous ACTIVE version becomes SUPERSEDED
 * PROPOSED   -> REJECTED    the owner rejected
 * ACTIVE     -> SUPERSEDED  a successor version became ACTIVE; effective_to = successor's effective_from - 1 day
 * </pre>
 */
public enum RulesetState {
    DRAFT,
    SIMULATED,
    PROPOSED,
    ACTIVE,
    SUPERSEDED,
    REJECTED;

    /** The states this state may move to. */
    public Set<RulesetState> next() {
        return switch (this) {
            case DRAFT -> EnumSet.of(SIMULATED);
            case SIMULATED -> EnumSet.of(DRAFT, PROPOSED);
            case PROPOSED -> EnumSet.of(ACTIVE, REJECTED);
            case ACTIVE -> EnumSet.of(SUPERSEDED);
            case SUPERSEDED, REJECTED -> EnumSet.noneOf(RulesetState.class);
        };
    }

    public boolean canMoveTo(RulesetState target) {
        return next().contains(target);
    }

    /** True when the definition may still change (DRAFT and SIMULATED custom versions). */
    public boolean isEditable() {
        return this == DRAFT || this == SIMULATED;
    }

    /** True for the states that carry an effective date range (ACTIVE and SUPERSEDED). */
    public boolean isEffective() {
        return this == ACTIVE || this == SUPERSEDED;
    }
}
