package app.mizan.intake.internal.template;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.Objects;

/**
 * Where a statement-level value or a declared total is read ({@link TemplateDsl#statement()},
 * {@link TemplateDsl#totals()}). JSON: an object with a {@code "source"} discriminator. A {@code sheet} of null means
 * the data sheet (for CSV: the file). Rows that a {@link LabeledValue} of the data sheet reads are never data rows.
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, include = JsonTypeInfo.As.PROPERTY, property = "source")
@JsonSubTypes({
        @JsonSubTypes.Type(value = ValueSource.Cell.class, name = "CELL"),
        @JsonSubTypes.Type(value = ValueSource.LabeledValue.class, name = "LABELED_VALUE"),
        @JsonSubTypes.Type(value = ValueSource.DataColumn.class, name = "DATA_COLUMN"),
        @JsonSubTypes.Type(value = ValueSource.DateRangeCell.class, name = "DATE_RANGE_CELL"),
        @JsonSubTypes.Type(value = ValueSource.FileName.class, name = "FILE_NAME"),
        @JsonSubTypes.Type(value = ValueSource.Constant.class, name = "CONSTANT"),
        @JsonSubTypes.Type(value = ValueSource.EntityOpeningDate.class, name = "ENTITY_OPENING_DATE")})
public sealed interface ValueSource {

    /** Which value of a data column. */
    enum Pick {
        /** The value in the first data row. */
        FIRST,
        /** The value in the last data row. */
        LAST,
        /** The smallest value (dates, amounts). */
        MIN,
        /** The largest value. */
        MAX
    }

    /** Which date of a two-date cell. */
    enum RangePart {
        FIRST,
        SECOND
    }

    /** What to take from the uploaded file's name. */
    enum FileNamePart {
        /** The name without directories and extension, e.g. {@code opening-tb}. */
        STEM,
        /** The first {@code yyyy-MM} token as the first day of that month ({@code swift-statement-2026-10.csv}). */
        MONTH_START,
        /** The first {@code yyyy-MM} token as the last day of that month. */
        MONTH_END,
        /** The first {@code yyyy-MM-dd} token. */
        DATE
    }

    /** A fixed cell, e.g. {@code {"source": "CELL", "sheet": "ملخص", "cell": "B4"}}. */
    @Schema(name = "ValueSourceCell")
    record Cell(String sheet, String cell) implements ValueSource {

        public Cell {
            Refs.requireCell(cell, "cell");
            Refs.optionalSheet(sheet);
        }
    }

    /**
     * The value next to a label: the cell in {@code valueColumn} of the first row (top-down) whose {@code labelColumn}
     * cell equals {@code label} (compared with {@code ArabicText.normalizeForMatch}). Footers ({@code TOTAL} in A)
     * and summary blocks whose row moves with the data use it.
     */
    @Schema(name = "ValueSourceLabeledValue")
    record LabeledValue(String sheet, String labelColumn, String label, String valueColumn) implements ValueSource {

        public LabeledValue {
            Refs.optionalSheet(sheet);
            Refs.requireColumn(labelColumn, "labelColumn");
            Refs.requireText(label, "label");
            Refs.requireColumn(valueColumn, "valueColumn");
        }
    }

    /**
     * A value of the data rows, from a bound {@code field}, a column found by {@code header} text, or a column
     * {@code column} letter (exactly one of the three), picked with {@code pick}.
     */
    @Schema(name = "ValueSourceDataColumn")
    record DataColumn(CanonicalField field, List<String> header, String column, Pick pick) implements ValueSource {

        public DataColumn {
            header = header == null ? null : List.copyOf(header);
            int given = (field != null ? 1 : 0) + (header != null ? 1 : 0) + (column != null ? 1 : 0);
            if (given != 1) {
                throw new IllegalArgumentException("DATA_COLUMN takes exactly one of field, header, column");
            }
            if (header != null) {
                Refs.requireHeaderPath(header);
            }
            if (column != null) {
                Refs.requireColumn(column, "column");
            }
            Objects.requireNonNull(pick, "pick");
        }
    }

    /** A cell that holds two dates, e.g. {@code من 01/11/2026 إلى 30/11/2026}: the first or the second. */
    @Schema(name = "ValueSourceDateRangeCell")
    record DateRangeCell(String sheet, String cell, RangePart part) implements ValueSource {

        public DateRangeCell {
            Refs.optionalSheet(sheet);
            Refs.requireCell(cell, "cell");
            Objects.requireNonNull(part, "part");
        }
    }

    /** A value taken from the uploaded file's name. */
    @Schema(name = "ValueSourceFileName")
    record FileName(FileNamePart part) implements ValueSource {

        public FileName {
            Objects.requireNonNull(part, "part");
        }
    }

    /** A literal, e.g. a statement ref for files that have none. */
    @Schema(name = "ValueSourceConstant")
    record Constant(String value) implements ValueSource {

        public Constant {
            Refs.requireText(value, "value");
        }
    }

    /** The legal entity's {@code opening_period_end} (go-live files). */
    @Schema(name = "ValueSourceEntityOpeningDate")
    record EntityOpeningDate() implements ValueSource {
    }
}
