package app.mizan.ai;

/** Token usage; every member is null when unknown (authored fixtures, baselines). Thinking is part of output. */
public record AiUsage(Long inputTokens, Long outputTokens, Long thinkingTokens, Long cacheReadTokens,
                      Long cacheWriteTokens) {

    public static final AiUsage UNKNOWN = new AiUsage(null, null, null, null, null);
}
