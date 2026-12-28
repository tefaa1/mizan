package app.mizan.reporting;

import java.util.List;

/**
 * Export template SPI (r2b 11.8): a file layout for the journals of one export batch. Implementations are beans of the
 * reporting module, picked by {@link #target()}.
 */
public interface ExportTemplate {

    ExportTarget target();

    boolean supportsScope(ExportScope scope);

    /** The header row's column names. */
    List<String> header();

    /** The rendered data rows of the batch (CSV-safe cells, each ending with CRLF). */
    List<String> rows(ExportBatch batch);

    String fileName(ExportBatch batch);
}
