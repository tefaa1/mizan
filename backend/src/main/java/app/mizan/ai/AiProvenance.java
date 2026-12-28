package app.mizan.ai;

/** Where an answer came from. */
public enum AiProvenance {
    /** A live model call. */
    LIVE,
    /** A replay of a recorded live answer. */
    RECORDED,
    /** A replay of a hand-written fixture: no model produced it. */
    AUTHORED,
    /** The feature's deterministic offline baseline. */
    BASELINE
}
