package app.mizan.intake.internal.read;

import app.mizan.intake.internal.template.FileFormat;
import app.mizan.intake.internal.template.TemplateDsl.CsvOptions;
import java.io.IOException;
import java.io.StringReader;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;

/**
 * Reads CSV (RFC 4180 through commons-csv: quoted fields, embedded newlines, CRLF or LF) into one unnamed sheet. A
 * record is a row (an empty line is a blank row); every cell is TEXT.
 */
public final class CsvFiles {

    private CsvFiles() {
    }

    /** The delimiter that occurs most often on line 1 (outside quotes): comma, semicolon, tab or pipe. */
    public static char detectDelimiter(String firstLine) {
        char[] candidates = {',', ';', '\t', '|'};
        int[] counts = new int[candidates.length];
        boolean quoted = false;
        for (int i = 0; i < firstLine.length(); i++) {
            char c = firstLine.charAt(i);
            if (c == '"') {
                quoted = !quoted;
            } else if (!quoted) {
                for (int k = 0; k < candidates.length; k++) {
                    if (c == candidates[k]) {
                        counts[k]++;
                    }
                }
            }
        }
        int best = 0;
        for (int k = 1; k < candidates.length; k++) {
            if (counts[k] > counts[best]) {
                best = k;
            }
        }
        return candidates[best];
    }

    /** Whether line 1 holds a delimiter at all. */
    public static boolean hasDelimiter(String firstLine) {
        return firstLine.indexOf(',') >= 0 || firstLine.indexOf(';') >= 0 || firstLine.indexOf('\t') >= 0
                || firstLine.indexOf('|') >= 0;
    }

    public static char delimiter(CsvOptions.Delimiter delimiter) {
        return switch (delimiter) {
            case COMMA -> ',';
            case SEMICOLON -> ';';
            case TAB -> '\t';
            case PIPE -> '|';
        };
    }

    /** Reads with the template's options; null options = AUTO encoding and the detected delimiter. */
    public static RawBook read(byte[] bytes, CsvOptions options) {
        String text = TextFiles.decode(bytes, options == null ? null : options.encoding());
        char delimiter = options == null ? detectDelimiter(TextFiles.firstLine(text)) : delimiter(options.delimiter());
        return read(text, delimiter);
    }

    static RawBook read(String text, char delimiter) {
        CSVFormat format = CSVFormat.RFC4180.builder()
                .setDelimiter(delimiter)
                .setIgnoreEmptyLines(false)
                .get();
        RawSheet sheet = new RawSheet("", 1, false);
        try (CSVParser parser = CSVParser.parse(new StringReader(text), format)) {
            int row = 0;
            for (CSVRecord record : parser) {
                row++;
                if (row > TextFiles.MAX_ROWS) {
                    throw ReadFailure.unsafe("More than " + TextFiles.MAX_ROWS + " rows");
                }
                if (record.size() > TextFiles.MAX_COLUMNS) {
                    throw ReadFailure.unsafe("Row " + row + " has more than " + TextFiles.MAX_COLUMNS + " columns");
                }
                List<RawCell> cells = new ArrayList<>();
                for (int column = 0; column < record.size(); column++) {
                    String value = record.get(column);
                    if (value.length() > TextFiles.MAX_CELL_CHARS) {
                        throw ReadFailure.unsafe("Cell " + Columns.letter(column) + row + " is longer than 32 KB");
                    }
                    if (!value.isBlank()) {
                        cells.add(RawCell.text(column, value));
                    }
                }
                sheet.putRow(row, cells);
            }
        } catch (IOException | UncheckedIOException | IllegalStateException e) {
            throw new ReadFailure(app.mizan.intake.internal.RejectReason.UNSUPPORTED_FORMAT,
                    "The CSV cannot be read: " + e.getMessage(), e);
        }
        return new RawBook(FileFormat.CSV, List.of(sheet), false, null);
    }
}
