package app.mizan.ai;

/** The kinds of trace events (r3.md 3.7). */
public enum AiTraceKind {
    INPUT_RECEIVED,
    PROMPT_BUILT,
    MODEL_TURN_STARTED,
    TOOL_CALLED,
    TOOL_RESULT,
    MODEL_OUTPUT,
    VALIDATOR,
    REJECTED,
    STATE_TRANSITION,
    REFUSAL,
    FALLBACK_PATH,
    PROGRESS_NOTE
}
