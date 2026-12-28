package app.mizan.ai.metering;

import app.mizan.ai.AiOutcome;
import app.mizan.ai.AiProvenance;
import app.mizan.ai.AiUsage;
import java.time.LocalDate;

/**
 * What an adapter answers, before metering. {@code value} is non-null only with {@link AiOutcome#OK}.
 *
 * @param costUsdMicros   null when it is not known
 * @param budgetUsdMicros what the budgets are charged: an upper estimate where the cost of a LIVE call is not known, null
 *                        where nothing can have been billed
 */
public record Answer<T>(T value, AiOutcome outcome, String detail, AiProvenance provenance, String answeredModel,
                        boolean fallback, String stopReason, String refusalCategory, AiUsage usage, Long costUsdMicros,
                        Long budgetUsdMicros, LocalDate recordedOn) {

    public Answer(T value, AiOutcome outcome, String detail, AiProvenance provenance, String answeredModel,
            boolean fallback, String stopReason, String refusalCategory, AiUsage usage, Long costUsdMicros,
            LocalDate recordedOn) {
        this(value, outcome, detail, provenance, answeredModel, fallback, stopReason, refusalCategory, usage,
                costUsdMicros, null, recordedOn);
    }

    /** A LIVE call that ended without an answer and may have been billed. */
    public static <T> Answer<T> failed(AiOutcome outcome, String detail, Long budgetUsdMicros) {
        return new Answer<>(null, outcome, detail, AiProvenance.LIVE, null, false, null, null, AiUsage.UNKNOWN, null,
                budgetUsdMicros, null);
    }

    /** A call that ended without a model answer. */
    public static <T> Answer<T> none(AiOutcome outcome, String detail, AiProvenance provenance) {
        return new Answer<>(null, outcome, detail, provenance, null, false, null, null, AiUsage.UNKNOWN, null, null);
    }
}
