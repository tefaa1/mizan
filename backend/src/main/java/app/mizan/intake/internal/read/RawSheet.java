package app.mizan.intake.internal.read;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.NavigableMap;
import java.util.TreeMap;

/**
 * One sheet of a file: its non-blank cells by row (1-based) and column (zero-based), its merged regions and its
 * visibility. A CSV file and an MT940 file have one unnamed sheet ({@code name} is empty).
 */
public final class RawSheet {

    private final String name;
    private final int position;
    private final boolean hidden;
    private final NavigableMap<Integer, RawCell[]> rows = new TreeMap<>();
    private final List<CellRange> merged = new ArrayList<>();
    private int columnCount;

    public RawSheet(String name, int position, boolean hidden) {
        this.name = name == null ? "" : name;
        this.position = position;
        this.hidden = hidden;
    }

    public String name() {
        return name;
    }

    /** 1 = the first sheet of the workbook. */
    public int position() {
        return position;
    }

    public boolean hidden() {
        return hidden;
    }

    /** Adds a row's cells (only non-blank ones; the array may hold nulls). */
    void putRow(int row, List<RawCell> cells) {
        if (cells.isEmpty()) {
            return;
        }
        int width = 0;
        for (RawCell cell : cells) {
            width = Math.max(width, cell.column() + 1);
        }
        RawCell[] array = new RawCell[width];
        for (RawCell cell : cells) {
            array[cell.column()] = cell;
        }
        rows.put(row, array);
        columnCount = Math.max(columnCount, width);
    }

    void addMerged(CellRange range) {
        merged.add(range);
    }

    /** The cell, or null when blank. */
    public RawCell cell(int row, int column) {
        RawCell[] cells = rows.get(row);
        if (cells == null || column < 0 || column >= cells.length) {
            return null;
        }
        return cells[column];
    }

    /** The cell's text, or null when blank. */
    public String text(int row, int column) {
        RawCell cell = cell(row, column);
        return cell == null ? null : cell.text();
    }

    /** The non-blank cells of a row in column order. */
    public List<RawCell> cells(int row) {
        RawCell[] cells = rows.get(row);
        if (cells == null) {
            return List.of();
        }
        List<RawCell> list = new ArrayList<>();
        for (RawCell cell : cells) {
            if (cell != null) {
                list.add(cell);
            }
        }
        return list;
    }

    public boolean isBlank(int row) {
        return !rows.containsKey(row);
    }

    /** The last row holding a non-blank cell, 0 for an empty sheet. */
    public int lastRow() {
        return rows.isEmpty() ? 0 : rows.lastKey();
    }

    /** Rows that hold at least one non-blank cell. */
    public int nonBlankRowCount() {
        return rows.size();
    }

    /** The number of columns up to the last non-blank cell of any row. */
    public int columnCount() {
        return columnCount;
    }

    public List<CellRange> merged() {
        return Collections.unmodifiableList(merged);
    }

    /** The merged region that contains the cell, or null. */
    public CellRange mergedAt(int row, int column) {
        for (CellRange range : merged) {
            if (range.contains(row, column)) {
                return range;
            }
        }
        return null;
    }

    /**
     * The text a header cell shows: its own text, or the text of the top-left cell of the merged region it belongs to
     * (a merged parent repeats over its children).
     */
    public String headerText(int row, int column) {
        String own = text(row, column);
        if (own != null) {
            return own;
        }
        CellRange range = mergedAt(row, column);
        return range == null ? null : text(range.firstRow(), range.firstColumn());
    }
}
