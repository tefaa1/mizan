package app.mizan.ai;

/** The one port to a model. */
public interface AiGateway {

    /**
     * Runs one structured call and writes exactly one {@code ai_call} row in its own transaction before returning.
     * Never throws for model-side failures: read {@code meta.outcome()}.
     */
    <T> AiResult<T> call(AiRequest<T> request);
}
