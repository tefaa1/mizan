package app.mizan.intake.internal.template;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * A statement template, DSL version 1 (docs/spec/intake.md section 6): how to read one layout into canonical lines. The
 * constructor checks the structure; {@link TemplateDslRules} checks it against a statement kind, and the mapper's
 * validators check it against a file (every mapped header must exist verbatim after canonicalization).
 *
 * <p>Rows and columns are as a user sees them: rows count from 1, columns are letters ({@code A} is the first CSV
 * field too). MT940 templates have only {@code dslVersion}, {@code format} and optionally {@code currency}: the
 * built-in parser reads the tags.
 *
 * @param dslVersion  always {@value #VERSION}
 * @param format      CSV, XLSX or MT940
 * @param csv         CSV only: encoding and delimiter (null = AUTO, comma)
 * @param sheet       XLSX only: the data sheet (null = the first sheet)
 * @param header      header rows: first row and count (1 or 2; with 2, merged parents repeat over their children)
 * @param data        first data row and where the data ends
 * @param columns     column bindings, each canonical field at most once
 * @param valueMaps   per CODE field: printed value -> canonical code (keys compare with normalizeForMatch)
 * @param defaults    per field: the value when the column is missing or the cell blank (e.g. LINE_TYPE = PARCEL)
 * @param numbers     digit set, separators and sign convention (null = AUTO, '.', ',', SIGNED)
 * @param dates       how text dates read (null = YMD); date cells are read natively
 * @param weightUnit  unit of WEIGHT (null = KG)
 * @param currency    ISO 4217 code when the file has no currency (null = the CURRENCY field or the entity's currency)
 * @param rowFilters  rows of the data region that are not lines
 * @param statement   statement-level values (ref, dates, period, account, balances)
 * @param totals      totals the footer or summary declares (tier 1 of the oracle)
 */
public record TemplateDsl(
        int dslVersion,
        FileFormat format,
        CsvOptions csv,
        SheetLocator sheet,
        HeaderRows header,
        DataRows data,
        List<ColumnBinding> columns,
        Map<CanonicalField, Map<String, String>> valueMaps,
        Map<CanonicalField, String> defaults,
        NumberFormat numbers,
        DateFormat dates,
        WeightUnit weightUnit,
        String currency,
        List<RowFilter> rowFilters,
        Map<StatementField, ValueSource> statement,
        Map<DeclaredTotal, ValueSource> totals) {

    public static final int VERSION = 1;

    private static final Pattern CURRENCY = Pattern.compile("[A-Z]{3}");

    public TemplateDsl {
        if (dslVersion != VERSION) {
            throw new IllegalArgumentException("dslVersion must be " + VERSION + ", was " + dslVersion);
        }
        Objects.requireNonNull(format, "format");
        columns = columns == null ? List.of() : List.copyOf(columns);
        valueMaps = copyValueMaps(valueMaps);
        defaults = defaults == null ? Map.of() : copyEnumMap(defaults, CanonicalField.class);
        rowFilters = rowFilters == null ? List.of() : List.copyOf(rowFilters);
        statement = statement == null ? Map.of() : copyEnumMap(statement, StatementField.class);
        totals = totals == null ? Map.of() : copyEnumMap(totals, DeclaredTotal.class);
        if (currency != null && !CURRENCY.matcher(currency).matches()) {
            throw new IllegalArgumentException("currency must be an ISO 4217 code, was " + currency);
        }
        if (format == FileFormat.MT940) {
            if (csv != null || sheet != null || header != null || data != null || !columns.isEmpty()
                    || !valueMaps.isEmpty() || !defaults.isEmpty() || numbers != null || dates != null
                    || weightUnit != null || !rowFilters.isEmpty() || !statement.isEmpty() || !totals.isEmpty()) {
                throw new IllegalArgumentException(
                        "An MT940 template takes only dslVersion, format and currency: the built-in parser reads the tags");
            }
        } else {
            Objects.requireNonNull(header, "header");
            Objects.requireNonNull(data, "data");
            if (data.firstRow() <= header.lastRow()) {
                throw new IllegalArgumentException("data.firstRow must come after the header rows");
            }
            if (columns.isEmpty()) {
                throw new IllegalArgumentException("columns must bind at least one field");
            }
            Set<CanonicalField> bound = EnumSet.noneOf(CanonicalField.class);
            for (ColumnBinding binding : columns) {
                if (!bound.add(binding.field())) {
                    throw new IllegalArgumentException("Field " + binding.field() + " is bound twice");
                }
            }
            if (format == FileFormat.CSV) {
                if (sheet != null) {
                    throw new IllegalArgumentException("sheet applies to XLSX templates only");
                }
                for (ValueSource source : sources(statement, totals)) {
                    if (sheetOf(source) != null) {
                        throw new IllegalArgumentException("A CSV template cannot name a sheet");
                    }
                }
            }
            if (format == FileFormat.XLSX && csv != null) {
                throw new IllegalArgumentException("csv applies to CSV templates only");
            }
            if (format == FileFormat.CSV && csv == null) {
                csv = new CsvOptions(null, null);
            }
            if (numbers == null) {
                numbers = NumberFormat.DEFAULT;
            }
            if (dates == null) {
                dates = DateFormat.YMD;
            }
            if (weightUnit == null) {
                weightUnit = WeightUnit.KG;
            }
        }
    }

    /** The binding of {@code field}, or null. */
    public ColumnBinding binding(CanonicalField field) {
        for (ColumnBinding binding : columns) {
            if (binding.field() == field) {
                return binding;
            }
        }
        return null;
    }

    /** Whether {@code field} is bound to a column or has a default. */
    public boolean provides(CanonicalField field) {
        return binding(field) != null || defaults.containsKey(field);
    }

    private static List<ValueSource> sources(Map<StatementField, ValueSource> statement,
            Map<DeclaredTotal, ValueSource> totals) {
        List<ValueSource> all = new ArrayList<>(statement.values());
        all.addAll(totals.values());
        return all;
    }

    private static String sheetOf(ValueSource source) {
        return switch (source) {
            case ValueSource.Cell cell -> cell.sheet();
            case ValueSource.LabeledValue labeled -> labeled.sheet();
            case ValueSource.DateRangeCell range -> range.sheet();
            default -> null;
        };
    }

    private static <K extends Enum<K>, V> Map<K, V> copyEnumMap(Map<K, V> source, Class<K> type) {
        EnumMap<K, V> copy = new EnumMap<>(type);
        source.forEach((key, value) -> copy.put(Objects.requireNonNull(key, "key"),
                Objects.requireNonNull(value, () -> "value of " + key)));
        return Collections.unmodifiableMap(copy);
    }

    private static Map<CanonicalField, Map<String, String>> copyValueMaps(
            Map<CanonicalField, Map<String, String>> source) {
        if (source == null) {
            return Map.of();
        }
        EnumMap<CanonicalField, Map<String, String>> copy = new EnumMap<>(CanonicalField.class);
        source.forEach((field, map) -> {
            Objects.requireNonNull(field, "valueMaps key");
            if (map == null || map.isEmpty()) {
                throw new IllegalArgumentException("valueMaps." + field + " must not be empty");
            }
            Map<String, String> entries = new LinkedHashMap<>();
            map.forEach((printed, code) -> {
                if (printed == null || printed.isBlank() || code == null || code.isBlank()) {
                    throw new IllegalArgumentException("valueMaps." + field + " has a blank entry");
                }
                entries.put(printed, code);
            });
            copy.put(field, Collections.unmodifiableMap(entries));
        });
        return Collections.unmodifiableMap(copy);
    }

    /**
     * CSV options.
     *
     * @param encoding  AUTO: a UTF-8 BOM or valid UTF-8 means UTF-8, anything else Windows-1256
     * @param delimiter the field separator
     */
    @Schema(name = "TemplateCsvOptions")
    public record CsvOptions(Encoding encoding, Delimiter delimiter) {

        public enum Encoding {
            AUTO,
            UTF_8,
            WINDOWS_1256
        }

        public enum Delimiter {
            COMMA,
            SEMICOLON,
            TAB,
            PIPE
        }

        public CsvOptions {
            if (encoding == null) {
                encoding = Encoding.AUTO;
            }
            if (delimiter == null) {
                delimiter = Delimiter.COMMA;
            }
        }
    }

    /**
     * The data sheet of a workbook: by {@code name} (as printed, compared after canonicalization) or by
     * {@code position} (1 = first sheet), exactly one.
     */
    @Schema(name = "TemplateSheetLocator")
    public record SheetLocator(String name, Integer position) {

        public SheetLocator {
            if ((name == null) == (position == null)) {
                throw new IllegalArgumentException("sheet takes exactly one of name, position");
            }
            Refs.optionalSheet(name);
            if (position != null && position < 1) {
                throw new IllegalArgumentException("sheet.position counts from 1, was " + position);
            }
        }
    }

    /**
     * Header rows.
     *
     * @param firstRow first header row (1-based)
     * @param rowCount 1 or 2; with two rows a column's header text is the pair (parent, child), and a cell merged over
     *                 both rows repeats its text
     */
    @Schema(name = "TemplateHeaderRows")
    public record HeaderRows(int firstRow, int rowCount) {

        public HeaderRows {
            if (firstRow < 1) {
                throw new IllegalArgumentException("header.firstRow counts from 1, was " + firstRow);
            }
            if (rowCount < 1 || rowCount > 2) {
                throw new IllegalArgumentException("header.rowCount is 1 or 2, was " + rowCount);
            }
        }

        public int lastRow() {
            return firstRow + rowCount - 1;
        }
    }

    /**
     * The data region.
     *
     * @param firstRow first data row (1-based, after the header)
     * @param end      LAST_ROW: up to the last row of the sheet (footer rows are removed by labels and filters);
     *                 FIRST_BLANK_ROW: up to the row before the first blank row
     */
    @Schema(name = "TemplateDataRows")
    public record DataRows(int firstRow, End end) {

        public enum End {
            LAST_ROW,
            FIRST_BLANK_ROW
        }

        public DataRows {
            if (firstRow < 2) {
                throw new IllegalArgumentException("data.firstRow must be 2 or more, was " + firstRow);
            }
            if (end == null) {
                end = End.LAST_ROW;
            }
        }
    }

    /**
     * Binds a column to a canonical field: by {@code header} (1 or 2 texts, one per header row, as printed) or by
     * {@code column} letter, exactly one.
     *
     * @param optional true when the column may be missing from a file (its field then takes its default or is absent);
     *                 omitted = false
     */
    @Schema(name = "TemplateColumnBinding")
    public record ColumnBinding(CanonicalField field, List<String> header, String column, Boolean optional) {

        public ColumnBinding {
            Objects.requireNonNull(field, "field");
            optional = Boolean.TRUE.equals(optional);
            header = header == null ? null : List.copyOf(header);
            if ((header == null) == (column == null)) {
                throw new IllegalArgumentException("Binding of " + field + " takes exactly one of header, column");
            }
            if (header != null) {
                Refs.requireHeaderPath(header);
            }
            if (column != null) {
                Refs.requireColumn(column, "column");
            }
        }
    }

    /**
     * How numbers written as text read (numeric cells are read as numbers).
     *
     * @param digits             expected digits; AUTO accepts both (canonicalization maps Arabic-Indic to ASCII)
     * @param decimalSeparator   DOT '.', COMMA ',' or ARABIC U+066B '٫'
     * @param thousandsSeparator NONE, COMMA, DOT, SPACE or ARABIC U+066C '٬' (null = COMMA after DOT, NONE after
     *                           COMMA, ARABIC after ARABIC)
     * @param sign               SIGNED (leading minus), PARENTHESES ({@code (22.96)}), TRAILING_MINUS ({@code 22.96-}),
     *                           or DEBIT_CREDIT (unsigned DEBIT and CREDIT columns; amount = credit - debit). A leading
     *                           minus is accepted under every convention.
     */
    @Schema(name = "TemplateNumberFormat")
    public record NumberFormat(DigitSet digits, DecimalSeparator decimalSeparator,
            ThousandsSeparator thousandsSeparator, SignConvention sign) {

        public static final NumberFormat DEFAULT = new NumberFormat(DigitSet.AUTO, DecimalSeparator.DOT,
                ThousandsSeparator.COMMA, SignConvention.SIGNED);

        public enum DigitSet {
            AUTO,
            LATIN,
            ARABIC_INDIC
        }

        public enum DecimalSeparator {
            DOT('.'),
            COMMA(','),
            ARABIC('٫');

            private final char symbol;

            DecimalSeparator(char symbol) {
                this.symbol = symbol;
            }

            public char symbol() {
                return symbol;
            }
        }

        public enum ThousandsSeparator {
            NONE('\0'),
            COMMA(','),
            DOT('.'),
            SPACE(' '),
            ARABIC('٬');

            private final char symbol;

            ThousandsSeparator(char symbol) {
                this.symbol = symbol;
            }

            /** The separator character; {@code '\0'} for NONE. */
            public char symbol() {
                return symbol;
            }
        }

        public enum SignConvention {
            SIGNED,
            PARENTHESES,
            TRAILING_MINUS,
            DEBIT_CREDIT
        }

        public NumberFormat {
            if (digits == null) {
                digits = DigitSet.AUTO;
            }
            if (decimalSeparator == null) {
                decimalSeparator = DecimalSeparator.DOT;
            }
            if (thousandsSeparator == null) {
                thousandsSeparator = switch (decimalSeparator) {
                    case DOT -> ThousandsSeparator.COMMA;
                    case COMMA -> ThousandsSeparator.NONE;
                    case ARABIC -> ThousandsSeparator.ARABIC;
                };
            }
            if (sign == null) {
                sign = SignConvention.SIGNED;
            }
            if (thousandsSeparator.symbol() == decimalSeparator.symbol()) {
                throw new IllegalArgumentException("The decimal and thousands separators must differ");
            }
        }
    }
}
