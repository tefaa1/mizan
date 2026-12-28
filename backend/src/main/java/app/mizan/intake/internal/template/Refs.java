package app.mizan.intake.internal.template;

import java.util.List;
import java.util.regex.Pattern;

/** Argument checks shared by the DSL records: column letters, A1 cell references, sheet names, header paths. */
final class Refs {

    private static final Pattern COLUMN = Pattern.compile("[A-Z]{1,3}");
    private static final Pattern CELL = Pattern.compile("[A-Z]{1,3}[1-9][0-9]{0,6}");

    private Refs() {
    }

    static void requireColumn(String column, String name) {
        if (column == null || !COLUMN.matcher(column).matches()) {
            throw new IllegalArgumentException(name + " must be a column letter (A..XFD), was " + column);
        }
    }

    static void requireCell(String cell, String name) {
        if (cell == null || !CELL.matcher(cell).matches()) {
            throw new IllegalArgumentException(name + " must be an A1 cell reference, was " + cell);
        }
    }

    static void optionalSheet(String sheet) {
        if (sheet != null && (sheet.isBlank() || sheet.length() > 31)) {
            throw new IllegalArgumentException("sheet must be a sheet name (1-31 characters), was " + sheet);
        }
    }

    static void requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " is required");
        }
        if (value.length() > 200) {
            throw new IllegalArgumentException(name + " is longer than 200 characters");
        }
    }

    /** One header text per header row (1 or 2), as printed; a merged parent repeats its text. */
    static void requireHeaderPath(List<String> header) {
        if (header.isEmpty() || header.size() > 2) {
            throw new IllegalArgumentException("header lists 1 or 2 texts (one per header row), was " + header);
        }
        for (String text : header) {
            requireText(text, "header text");
        }
    }

    static void requireLabels(List<String> labels) {
        if (labels == null || labels.isEmpty()) {
            throw new IllegalArgumentException("labels must not be empty");
        }
        for (String label : labels) {
            requireText(label, "label");
        }
    }
}
