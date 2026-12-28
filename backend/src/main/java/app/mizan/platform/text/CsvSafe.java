package app.mizan.platform.text;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * CSV cells that a spreadsheet cannot run as formulas (PRODUCT 8.9; the OWASP "CSV injection" rule) and that any RFC
 * 4180 reader parses back. Every module that writes CSV uses it: the disputes evidence CSV, the reporting exports and
 * the statement of account.
 *
 * <ul>
 *   <li>{@link #text}: any text, above all text that came from a file, a webhook or a user. When its first character,
 *       or its first character after leading spaces, is {@code =}, {@code +}, {@code -}, {@code @}, a tab or a carriage
 *       return, the cell starts with an apostrophe, which spreadsheets show as text and never evaluate. The value is
 *       otherwise unchanged (Arabic text and Arabic-Indic digits stay as they are).</li>
 *   <li>{@link #amount} and {@link #decimal}: numbers the writer computed itself, written plainly ({@code -150.00}). A
 *       number cell cannot run anything, so a leading minus is kept. A file whose rules forbid any leading minus (the
 *       evidence CSV) writes negative amounts through {@link #text} instead.</li>
 *   <li>Quoting: a cell holding a comma, a double quote, a CR or an LF is wrapped in double quotes, with inner quotes
 *       doubled. Rows end with CRLF ({@link #EOL}). {@link #BOM} lets Excel open UTF-8 Arabic text correctly.</li>
 * </ul>
 */
public final class CsvSafe {

    /** UTF-8 byte order mark, written once at the start of a file meant for spreadsheets. */
    public static final String BOM = "\uFEFF";

    /** RFC 4180 line end. */
    public static final String EOL = "\r\n";

    private CsvSafe() {
    }

    /** A text cell, made formula-safe and quoted when needed. {@code null} becomes an empty cell. */
    public static String text(String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        String safe = startsLikeFormula(value) ? "'" + value : value;
        return quoteIfNeeded(safe);
    }

    /** An amount in minor units at the currency's scale, written plainly: {@code amount(-15000, 2)} is {@code -150.00}. */
    public static String amount(long minor, int scale) {
        if (scale < 0) {
            throw new IllegalArgumentException("scale must not be negative: " + scale);
        }
        return BigDecimal.valueOf(minor, scale).toPlainString();
    }

    /** A decimal number written plainly (no exponent). {@code null} becomes an empty cell. */
    public static String decimal(BigDecimal value) {
        return value == null ? "" : value.toPlainString();
    }

    /** A whole number. */
    public static String integer(long value) {
        return Long.toString(value);
    }

    /** An ISO date ({@code 2026-12-02}). {@code null} becomes an empty cell. */
    public static String date(LocalDate value) {
        return value == null ? "" : value.toString();
    }

    /** One row of cells already rendered by this class, joined by commas and ended by {@link #EOL}. */
    public static String row(String... renderedCells) {
        return row(Arrays.asList(renderedCells));
    }

    /** One row of cells already rendered by this class, joined by commas and ended by {@link #EOL}. */
    public static String row(List<String> renderedCells) {
        Objects.requireNonNull(renderedCells, "renderedCells");
        StringBuilder line = new StringBuilder();
        for (int i = 0; i < renderedCells.size(); i++) {
            if (i > 0) {
                line.append(',');
            }
            String cell = renderedCells.get(i);
            line.append(cell == null ? "" : cell);
        }
        return line.append(EOL).toString();
    }

    /** A header or data row of plain text cells, each passed through {@link #text}. */
    public static String textRow(String... values) {
        return row(Arrays.stream(values).map(CsvSafe::text).toList());
    }

    /**
     * True when a rendered cell, read back as a spreadsheet would read it (outer quotes removed, doubled quotes undone),
     * cannot start a formula: it is empty, starts with the apostrophe of {@link #text}, or starts (after leading spaces)
     * with none of {@code = + - @}, tab or CR. With {@code allowNumbers}, a plain signed decimal number also passes.
     */
    public static boolean isFormulaSafe(String renderedCell, boolean allowNumbers) {
        if (renderedCell == null) {
            return true;
        }
        String cell = unquote(renderedCell);
        if (cell.isEmpty() || cell.charAt(0) == '\'') {
            return true;
        }
        if (allowNumbers && cell.matches("-?\\d+(\\.\\d+)?")) {
            return true;
        }
        return !startsLikeFormula(cell);
    }

    private static boolean startsLikeFormula(String value) {
        int i = 0;
        while (i < value.length() && value.charAt(i) == ' ') {
            i++;
        }
        if (i == value.length()) {
            return false;
        }
        char first = value.charAt(i);
        return first == '=' || first == '+' || first == '-' || first == '@' || first == '\t' || first == '\r'
                || (i == 0 && first == '\n');
    }

    private static String quoteIfNeeded(String value) {
        boolean needs = false;
        for (int i = 0; i < value.length() && !needs; i++) {
            char c = value.charAt(i);
            needs = c == ',' || c == '"' || c == '\r' || c == '\n';
        }
        return needs ? '"' + value.replace("\"", "\"\"") + '"' : value;
    }

    private static String unquote(String cell) {
        if (cell.length() >= 2 && cell.charAt(0) == '"' && cell.charAt(cell.length() - 1) == '"') {
            return cell.substring(1, cell.length() - 1).replace("\"\"", "\"");
        }
        return cell;
    }
}
