package app.mizan.reporting;

import java.util.List;

/**
 * The tie-out of an export. {@code state} is {@code MATCHES} when every difference is zero and the export balances,
 * else {@code DIFFERENCES}.
 */
public record ExportTieOut(boolean matches, String state, String currency, long exportedDebitMinor,
        long exportedCreditMinor, List<ExportTieOutRow> rows, List<ExportExclusion> excluded) {

    public static final String MATCHES = "MATCHES";
    public static final String DIFFERENCES = "DIFFERENCES";

    public ExportTieOut {
        rows = List.copyOf(rows);
        excluded = List.copyOf(excluded);
    }
}
