package app.mizan.ai;

/** How a call ended (r3.md 3.6). */
public enum AiOutcome {
    OK,
    REJECTED_BY_VALIDATOR,
    REFUSED,
    MAX_TOKENS,
    ERROR,
    FALLBACK_PATH
}
