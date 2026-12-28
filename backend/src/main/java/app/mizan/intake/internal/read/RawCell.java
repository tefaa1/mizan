package app.mizan.intake.internal.read;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Objects;

/**
 * One non-blank cell as the file holds it. CSV and MT940 cells are always TEXT. XLSX cells keep their type: a number
 * keeps its exact decimal ({@code number}, from the raw value, never double arithmetic), a date-styled number also
 * has its {@code date} (1900 or 1904 system). Formulas are never evaluated: the cached value is read. {@code text} is
 * the display form used by the grid: the string as written, a plain decimal, an ISO date, TRUE/FALSE or the error
 * code.
 *
 * @param column zero-based column index
 */
public record RawCell(int column, Kind kind, String text, BigDecimal number, LocalDate date) {

    /** What a cell holds. */
    public enum Kind {
        TEXT,
        NUMBER,
        DATE,
        BOOLEAN,
        ERROR
    }

    public RawCell {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(text, "text");
    }

    public static RawCell text(int column, String text) {
        return new RawCell(column, Kind.TEXT, text, null, null);
    }

    public static RawCell number(int column, BigDecimal number) {
        return new RawCell(column, Kind.NUMBER, number.toPlainString(), number, null);
    }

    public static RawCell date(int column, LocalDate date, BigDecimal serial) {
        return new RawCell(column, Kind.DATE, date.toString(), serial, date);
    }

    public boolean isText() {
        return kind == Kind.TEXT;
    }
}
