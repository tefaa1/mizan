package app.mizan.ai;

/**
 * @param reason     null when available; {@code ai-disabled} or {@code ai_budget_exhausted}
 * @param switchName {@code tenant} or {@code feature} for {@code ai-disabled}; null otherwise
 */
public record AiAvailability(boolean available, String reason, String switchName) {

    public static final String DISABLED = "ai-disabled";
    public static final String BUDGET_EXHAUSTED = "ai_budget_exhausted";

    public static final AiAvailability AVAILABLE = new AiAvailability(true, null, null);
}
