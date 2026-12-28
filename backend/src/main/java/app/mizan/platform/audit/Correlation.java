package app.mizan.platform.audit;

import java.util.Optional;
import java.util.UUID;
import org.slf4j.MDC;

/**
 * The correlation id of the current unit of work: one per web request (also returned as the {@value #HEADER} response
 * header) and the work item id for a job. It goes into log lines (MDC key {@value #MDC_KEY}) and into
 * {@code audit_event.correlation_id}, so the events written by one request or job can be found together.
 */
public final class Correlation {

    public static final String MDC_KEY = "correlationId";
    public static final String HEADER = "X-Correlation-Id";

    private Correlation() {
    }

    /** The correlation id of the current thread, if one is set and well-formed. */
    public static Optional<UUID> current() {
        String value = MDC.get(MDC_KEY);
        if (value == null) {
            return Optional.empty();
        }
        try {
            return Optional.of(UUID.fromString(value));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }
}
