package app.mizan.tax.internal;

import java.time.LocalDate;
import java.util.List;
import tools.jackson.databind.JsonNode;

/**
 * The ETA document APIs the sync uses (Search Documents and the raw document; r2a 5.1, 6.6). R2 has one
 * implementation: the in-process mock {@code app.mizan.tax.mock.MockEtaApi} (labeled "Mock provider").
 */
public interface EtaApi {

    /** One page of Search Documents: SDK member names ({@code uuid}, {@code internalId}, {@code status}, ...). */
    record SearchPage(List<JsonNode> result, String continuationToken) {
    }

    /**
     * Searches the taxpayer's documents of a direction submitted in [{@code from}, {@code to}].
     *
     * @throws EtaException 400 {@code window_too_wide} above 30 days, 429 above the rate
     */
    SearchPage search(String taxpayerId, String direction, LocalDate from, LocalDate to, int pageSize,
            String continuationToken);

    /** The full document by uuid. @throws EtaException 404 when unknown, 429 above the rate */
    JsonNode raw(String taxpayerId, String uuid);

    /** An error answer of the ETA API. */
    final class EtaException extends RuntimeException {

        private final int status;
        private final String code;
        private final long retryAfterSeconds;

        public EtaException(int status, String code, long retryAfterSeconds) {
            super("ETA answered " + status + " " + code);
            this.status = status;
            this.code = code;
            this.retryAfterSeconds = retryAfterSeconds;
        }

        public int status() {
            return status;
        }

        public String code() {
            return code;
        }

        public long retryAfterSeconds() {
            return retryAfterSeconds;
        }
    }
}
