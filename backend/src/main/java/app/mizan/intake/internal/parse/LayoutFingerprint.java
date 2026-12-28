package app.mizan.intake.internal.parse;

import app.mizan.intake.internal.read.CellRange;
import app.mizan.intake.internal.read.Mt940;
import app.mizan.intake.internal.read.RawBook;
import app.mizan.intake.internal.read.RawCell;
import app.mizan.intake.internal.read.RawSheet;
import app.mizan.intake.internal.template.FileFormat;
import app.mizan.platform.text.ArabicText;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.StringJoiner;

/**
 * The layout fingerprint, version {@code layout/1} (docs/spec/intake.md 6.9): one deterministic function of a file's
 * data sheet, header row(s), column count and header cells, computed from files only (never from a DSL), so a template
 * lookup is one equality.
 */
public final class LayoutFingerprint {

    public static final String VERSION = "layout/1";
    static final int HEADER_SCAN_ROWS = 30;
    private static final char UNIT = '\u001F';
    private static final char RECORD = '\u001E';

    private LayoutFingerprint() {
    }

    /**
     * What the detector found.
     *
     * @param dataSheet      the data sheet (null for MT940)
     * @param headerRow      first header row, 0 when none was found
     * @param headerRowCount 1 or 2 (0 when none)
     * @param columnCount    columns up to the last non-blank header cell
     * @param signature      the hashed text
     */
    public record Layout(String fingerprint, RawSheet dataSheet, int headerRow, int headerRowCount, int columnCount,
            String signature) {

        public boolean twoRowHeader() {
            return headerRowCount == 2;
        }
    }

    public static Layout of(RawBook book) {
        if (book.format() == FileFormat.MT940 || book.format() == FileFormat.CAMT053) {
            Mt940.Statement statement = book.mt940();
            String signature = VERSION + "\n" + book.format() + "\n" + (statement == null ? "" : statement.bic());
            return new Layout(sha256(signature), null, 0, 0, 0, signature);
        }
        RawSheet data = dataSheet(book);
        int headerRow = 0;
        int best = 0;
        int scanTo = Math.min(HEADER_SCAN_ROWS, data.lastRow());
        for (int row = 1; row <= scanTo; row++) {
            if (!allText(data, row)) {
                continue;
            }
            int filled = covered(data, row);
            if (filled > best) {
                best = filled;
                headerRow = row;
            }
        }
        int rowCount = 0;
        if (headerRow > 0) {
            rowCount = 1;
            int next = headerRow + 1;
            if (!data.isBlank(next) && allText(data, next)
                    && (hasMergedCells(data, headerRow) || childUnderBlank(data, headerRow, next))) {
                rowCount = 2;
            }
        }
        int columns = 0;
        for (int r = headerRow; r > 0 && r < headerRow + rowCount; r++) {
            for (int c = 0; c < data.columnCount(); c++) {
                if (data.headerText(r, c) != null) {
                    columns = Math.max(columns, c + 1);
                }
            }
        }
        StringJoiner sheets = new StringJoiner(String.valueOf(UNIT));
        for (RawSheet sheet : book.sheets()) {
            if (!sheet.hidden()) {
                sheets.add(norm(sheet.name()));
            }
        }
        StringJoiner headerRows = new StringJoiner(",");
        StringJoiner cells = new StringJoiner(String.valueOf(RECORD));
        for (int r = headerRow; r > 0 && r < headerRow + rowCount; r++) {
            headerRows.add(Integer.toString(r));
            StringJoiner rowCells = new StringJoiner(String.valueOf(UNIT));
            for (int c = 0; c < columns; c++) {
                rowCells.add(norm(data.text(r, c)));
            }
            cells.add(rowCells.toString());
        }
        String signature = String.join("\n", VERSION, book.format().name(), sheets.toString(),
                headerRow == 0 ? "0" : headerRows.toString(), Integer.toString(columns), cells.toString());
        return new Layout(sha256(signature), data, headerRow, rowCount, columns, signature);
    }

    /** CSV: the file. XLSX: the visible sheet with the most non-blank rows (the first one on ties). */
    public static RawSheet dataSheet(RawBook book) {
        RawSheet best = null;
        for (RawSheet sheet : book.sheets()) {
            if (sheet.hidden()) {
                continue;
            }
            if (best == null || sheet.nonBlankRowCount() > best.nonBlankRowCount()) {
                best = sheet;
            }
        }
        return best != null ? best : book.firstVisible();
    }

    /** Every non-blank cell of the row is text that is neither a number nor a date. */
    static boolean allText(RawSheet sheet, int row) {
        List<RawCell> cells = sheet.cells(row);
        if (cells.isEmpty()) {
            return false;
        }
        for (RawCell cell : cells) {
            if (!cell.isText() || NumberReader.looksNumeric(cell.text()) || DateReader.looksLikeDate(cell.text())) {
                return false;
            }
        }
        return true;
    }

    /** Columns whose header text (own, or of the merged region it belongs to) is non-blank. */
    static int covered(RawSheet sheet, int row) {
        int count = 0;
        for (int c = 0; c < sheet.columnCount(); c++) {
            if (sheet.headerText(row, c) != null) {
                count++;
            }
        }
        return count;
    }

    static boolean hasMergedCells(RawSheet sheet, int row) {
        for (CellRange range : sheet.merged()) {
            if (range.firstRow() == row && !range.isSingleCell()) {
                return true;
            }
        }
        return false;
    }

    private static boolean childUnderBlank(RawSheet sheet, int row, int next) {
        for (int c = 0; c < sheet.columnCount(); c++) {
            if (sheet.headerText(row, c) == null && sheet.text(next, c) != null) {
                return true;
            }
        }
        return false;
    }

    /** The header path of a column: the distinct non-blank header texts top-down (merged parents repeat). */
    public static List<String> headerPath(RawSheet sheet, int firstRow, int rowCount, int column) {
        List<String> path = new ArrayList<>();
        String previous = null;
        for (int r = firstRow; r < firstRow + rowCount; r++) {
            String text = sheet.headerText(r, column);
            if (text == null || text.isBlank()) {
                continue;
            }
            String canonical = ArabicText.canonicalize(text).strip();
            if (!canonical.equals(previous)) {
                path.add(canonical);
            }
            previous = canonical;
        }
        return path;
    }

    private static String norm(String text) {
        return text == null ? "" : ArabicText.normalizeForMatch(text);
    }

    static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
