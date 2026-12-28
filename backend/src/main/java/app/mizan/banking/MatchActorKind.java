package app.mizan.banking;

/** Who proposed a match group ({@code banking.match_group.actor_kind}). */
public enum MatchActorKind {
    /** The deterministic matching engine; only RULE proposals may auto-approve (below the entity's ceiling). */
    RULE,
    /** A maker (matches:propose) through the workbench. */
    HUMAN,
    /** An accepted AI suggestion (R3); proposed_by is the analyst who accepted it; never auto-approved. */
    AI
}
