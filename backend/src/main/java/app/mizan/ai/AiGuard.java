package app.mizan.ai;

import java.time.Duration;

/** The switches and budgets of a use case for the bound tenant (r3.md 3.8). */
public interface AiGuard {

    /** HTTP side: throws a 409 {@code ai-disabled} or {@code ai_budget_exhausted} problem when unavailable. */
    void requireAvailable(AiUseCase useCase);

    /** Job side: never throws. */
    AiAvailability availability(AiUseCase useCase);

    /** The longest time one {@link AiGateway} call can take, for the lease of the job that makes it. */
    Duration longestCall();
}
