package app.mizan.ai;

/** A call's answer; {@code value} is non-null only when {@code meta.outcome()} is {@link AiOutcome#OK}. */
public record AiResult<T>(T value, AiCallMeta meta) {
}
