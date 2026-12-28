package app.mizan.intake.internal.read;

/**
 * A merged region: rows are 1-based, columns zero-based, both inclusive. {@link #toString()} is the A1 form
 * ({@code B1:E1}).
 */
public record CellRange(int firstRow, int lastRow, int firstColumn, int lastColumn) {

    public CellRange {
        if (firstRow < 1 || lastRow < firstRow || firstColumn < 0 || lastColumn < firstColumn) {
            throw new IllegalArgumentException("Invalid range rows " + firstRow + ".." + lastRow + ", columns "
                    + firstColumn + ".." + lastColumn);
        }
    }

    /** Parses {@code A1:B2} (or a single cell {@code A1}). */
    public static CellRange parse(String reference) {
        String[] parts = reference.strip().toUpperCase(java.util.Locale.ROOT).split(":");
        Columns.CellRef first = Columns.CellRef.parse(parts[0]);
        Columns.CellRef last = parts.length > 1 ? Columns.CellRef.parse(parts[1]) : first;
        return new CellRange(Math.min(first.row(), last.row()), Math.max(first.row(), last.row()),
                Math.min(first.column(), last.column()), Math.max(first.column(), last.column()));
    }

    public boolean contains(int row, int column) {
        return row >= firstRow && row <= lastRow && column >= firstColumn && column <= lastColumn;
    }

    public boolean isSingleCell() {
        return firstRow == lastRow && firstColumn == lastColumn;
    }

    @Override
    public String toString() {
        return Columns.letter(firstColumn) + firstRow + ":" + Columns.letter(lastColumn) + lastRow;
    }
}
