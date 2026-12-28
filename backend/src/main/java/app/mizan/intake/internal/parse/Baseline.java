package app.mizan.intake.internal.parse;

import app.mizan.intake.StatementKind;
import app.mizan.intake.internal.parse.LayoutFingerprint.Layout;
import app.mizan.intake.internal.read.Columns;
import app.mizan.intake.internal.read.CsvFiles;
import app.mizan.intake.internal.read.RawBook;
import app.mizan.intake.internal.read.RawCell;
import app.mizan.intake.internal.read.RawSheet;
import app.mizan.intake.internal.read.TextFiles;
import app.mizan.intake.internal.template.CanonicalField;
import app.mizan.intake.internal.template.DateFormat;
import app.mizan.intake.internal.template.DeclaredTotal;
import app.mizan.intake.internal.template.FileFormat;
import app.mizan.intake.internal.template.RowFilter;
import app.mizan.intake.internal.template.StatementField;
import app.mizan.intake.internal.template.TemplateDsl;
import app.mizan.intake.internal.template.TemplateDsl.ColumnBinding;
import app.mizan.intake.internal.template.TemplateDsl.CsvOptions;
import app.mizan.intake.internal.template.TemplateDsl.NumberFormat;
import app.mizan.intake.internal.template.TemplateDslRules;
import app.mizan.intake.internal.template.ValueSource;
import app.mizan.intake.internal.template.ValueType;
import app.mizan.platform.text.ArabicText;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The deterministic baseline (docs/spec/intake.md section 7): drafts a template from a file whose layout no ACTIVE
 * template knows, from the header synonyms of {@code intake/baseline/lexicon.json}. It never activates anything; a
 * two-row header, an unknown header or an unknown status text ends it ("needs the mapper").
 */
public final class Baseline {

    public static final String LEXICON_RESOURCE = "intake/baseline/lexicon.json";
    private static final int SAMPLE_ROWS = 50;
    private static final Pattern YEAR_MONTH = Pattern.compile("(?<![0-9])[0-9]{4}-[0-9]{2}(?![0-9])");
    private static final Pattern INTEGER = Pattern.compile("[0-9]+");
    private static final Set<CanonicalField> VOCABULARY_FIELDS = java.util.EnumSet.of(CanonicalField.STATUS,
            CanonicalField.RETURN_REASON, CanonicalField.ADJUSTMENT_KIND, CanonicalField.LINE_TYPE,
            CanonicalField.DECISION, CanonicalField.ITEM_TYPE);

    /** A drafted template. */
    public record Draft(StatementKind kind, TemplateDsl dsl) {
    }

    private record KindLexicon(Map<String, CanonicalField> fields, Map<String, StatementField> statementColumns,
            Map<StatementField, List<String>> statementLabels, Map<DeclaredTotal, List<String>> totalLabels) {
    }

    private record Lexicon(Set<String> ignored, List<String> footers, Map<StatementKind, KindLexicon> kinds,
            Map<CanonicalField, Map<String, String>> valueMaps) {
    }

    private static volatile Lexicon lexicon;

    private Baseline() {
    }

    /** A draft for the file, or empty when the baseline cannot tell (the file needs the mapper). */
    public static Optional<Draft> draft(RawBook book, Layout layout, StatementKind hint, String fileName,
            CsvOptions.Delimiter csvDelimiter) {
        if (book.format() == FileFormat.MT940) {
            if (hint != null && hint != StatementKind.BANK) {
                return Optional.empty();
            }
            TemplateDsl dsl = new TemplateDsl(TemplateDsl.VERSION, FileFormat.MT940, null, null, null, null, null,
                    null, null, null, null, null, null, null, null, null);
            return Optional.of(new Draft(StatementKind.BANK, dsl));
        }
        if (layout.headerRow() == 0 || layout.twoRowHeader() || layout.dataSheet() == null) {
            return Optional.empty();
        }
        Lexicon lex = lexicon();
        List<StatementKind> candidates = hint != null ? List.of(hint) : List.copyOf(lex.kinds().keySet());
        List<Draft> drafts = new ArrayList<>();
        for (StatementKind kind : candidates) {
            KindLexicon kindLexicon = lex.kinds().get(kind);
            if (kindLexicon == null) {
                continue;
            }
            try {
                Draft draft = forKind(book, layout, kind, kindLexicon, lex, fileName, csvDelimiter);
                if (draft != null) {
                    drafts.add(draft);
                }
            } catch (IllegalArgumentException e) {
                // the kind does not fit this layout
            }
        }
        return drafts.size() == 1 ? Optional.of(drafts.getFirst()) : Optional.empty();
    }

    private static Draft forKind(RawBook book, Layout layout, StatementKind kind, KindLexicon kl, Lexicon lex,
            String fileName, CsvOptions.Delimiter csvDelimiter) {
        RawSheet sheet = layout.dataSheet();
        int headerRow = layout.headerRow();
        Map<CanonicalField, String> fieldHeaders = new LinkedHashMap<>();
        Map<CanonicalField, Integer> fieldColumns = new EnumMap<>(CanonicalField.class);
        Map<StatementField, String> statementHeaders = new EnumMap<>(StatementField.class);
        for (int c = 0; c < layout.columnCount(); c++) {
            String text = sheet.text(headerRow, c);
            if (text == null) {
                continue;
            }
            String normalized = ArabicText.normalizeForMatch(text);
            if (lex.ignored().contains(normalized)) {
                continue;
            }
            CanonicalField field = kl.fields().get(normalized);
            if (field != null) {
                if (fieldHeaders.containsKey(field)) {
                    return null;
                }
                fieldHeaders.put(field, ArabicText.canonicalize(text).strip());
                fieldColumns.put(field, c);
                continue;
            }
            StatementField statementField = kl.statementColumns().get(normalized);
            if (statementField != null) {
                statementHeaders.put(statementField, ArabicText.canonicalize(text).strip());
                continue;
            }
            return null;
        }
        if (fieldHeaders.isEmpty()) {
            return null;
        }

        // the data region and the footer
        int firstData = headerRow + 1;
        int footerRow = 0;
        String footerLabel = null;
        for (int row = firstData; row <= sheet.lastRow() && footerRow == 0; row++) {
            String a = sheet.text(row, 0);
            if (a == null) {
                continue;
            }
            String normalized = ArabicText.normalizeForMatch(a);
            for (String footer : lex.footers()) {
                if (ArabicText.normalizeForMatch(footer).equals(normalized)) {
                    footerRow = row;
                    footerLabel = ArabicText.canonicalize(a).strip();
                    break;
                }
            }
        }
        int lastData = footerRow > 0 ? footerRow - 1 : sheet.lastRow();
        boolean blankBeforeFooter = false;
        List<Integer> sample = new ArrayList<>();
        for (int row = firstData; row <= lastData; row++) {
            if (sheet.isBlank(row)) {
                blankBeforeFooter = true;
                continue;
            }
            if (sample.size() < SAMPLE_ROWS) {
                sample.add(row);
            }
        }
        if (sample.isEmpty()) {
            return null;
        }

        // numbers
        boolean latin = false;
        boolean arabic = false;
        boolean parentheses = false;
        boolean trailingMinus = false;
        boolean arabicDecimal = false;
        for (Map.Entry<CanonicalField, Integer> entry : fieldColumns.entrySet()) {
            if (entry.getKey().type() != ValueType.AMOUNT && entry.getKey().type() != ValueType.DECIMAL) {
                continue;
            }
            for (int row : sample) {
                RawCell cell = sheet.cell(row, entry.getValue());
                if (cell == null || !cell.isText()) {
                    continue;
                }
                String text = cell.text().strip();
                for (int i = 0; i < text.length(); i++) {
                    char ch = text.charAt(i);
                    latin |= ch >= '0' && ch <= '9';
                    arabic |= (ch >= '٠' && ch <= '٩') || (ch >= '۰' && ch <= '۹');
                    arabicDecimal |= ch == '٫';
                }
                parentheses |= text.startsWith("(") && text.endsWith(")");
                trailingMinus |= text.length() > 1 && text.endsWith("-");
            }
        }
        NumberFormat.DigitSet digits = latin && arabic ? NumberFormat.DigitSet.AUTO
                : arabic ? NumberFormat.DigitSet.ARABIC_INDIC : NumberFormat.DigitSet.AUTO;
        NumberFormat.SignConvention sign = fieldColumns.containsKey(CanonicalField.DEBIT)
                && fieldColumns.containsKey(CanonicalField.CREDIT) ? NumberFormat.SignConvention.DEBIT_CREDIT
                : parentheses ? NumberFormat.SignConvention.PARENTHESES
                : trailingMinus ? NumberFormat.SignConvention.TRAILING_MINUS : NumberFormat.SignConvention.SIGNED;
        NumberFormat numbers = arabicDecimal
                ? new NumberFormat(digits, NumberFormat.DecimalSeparator.ARABIC, NumberFormat.ThousandsSeparator.ARABIC,
                        sign)
                : new NumberFormat(digits, NumberFormat.DecimalSeparator.DOT, NumberFormat.ThousandsSeparator.COMMA,
                        sign);

        // dates
        List<String> dateTexts = new ArrayList<>();
        for (Map.Entry<CanonicalField, Integer> entry : fieldColumns.entrySet()) {
            if (entry.getKey().type() != ValueType.DATE) {
                continue;
            }
            for (int row : sample) {
                RawCell cell = sheet.cell(row, entry.getValue());
                if (cell != null && cell.isText()) {
                    dateTexts.add(cell.text());
                }
            }
        }
        DateFormat dates = DateFormat.YMD;
        if (!dateTexts.isEmpty()) {
            List<DateFormat> fits = new ArrayList<>();
            for (DateFormat format : List.of(DateFormat.YMD, DateFormat.DMY, DateFormat.MDY)) {
                if (dateTexts.stream().allMatch(text -> DateReader.read(text, format) != null)) {
                    fits.add(format);
                }
            }
            if (fits.isEmpty()) {
                return null;
            }
            dates = fits.getFirst();
        }

        // value maps
        Map<CanonicalField, Map<String, String>> valueMaps = new EnumMap<>(CanonicalField.class);
        for (Map.Entry<CanonicalField, Integer> entry : fieldColumns.entrySet()) {
            CanonicalField field = entry.getKey();
            if (!VOCABULARY_FIELDS.contains(field)) {
                continue;
            }
            Map<String, String> known = lex.valueMaps().getOrDefault(field, Map.of());
            Map<String, String> map = new LinkedHashMap<>();
            Set<String> seen = new LinkedHashSet<>();
            for (int row = firstData; row <= lastData; row++) {
                String text = sheet.text(row, entry.getValue());
                if (text != null) {
                    seen.add(ArabicText.canonicalize(text).strip());
                }
            }
            for (String printed : seen) {
                String code = known.get(ArabicText.normalizeForMatch(printed));
                if (code == null) {
                    return null;
                }
                map.put(printed, code);
            }
            if (!map.isEmpty()) {
                valueMaps.put(field, map);
            }
        }

        // rows
        List<RowFilter> filters = new ArrayList<>();
        filters.add(new RowFilter.SkipBlank());
        if (footerLabel != null) {
            filters.add(new RowFilter.StopAtLabel("A", List.of(footerLabel)));
        }
        TemplateDsl.DataRows.End end = footerRow > 0 && blankBeforeFooter ? TemplateDsl.DataRows.End.FIRST_BLANK_ROW
                : TemplateDsl.DataRows.End.LAST_ROW;

        // statement values
        String sheetName = book.format() == FileFormat.XLSX && sheet.position() != 1 ? sheet.name() : null;
        String sourceSheet = book.format() == FileFormat.XLSX ? sheet.name() : null;
        Map<StatementField, ValueSource> statement = new EnumMap<>(StatementField.class);
        statementHeaders.forEach((field, header) -> statement.put(field,
                new ValueSource.DataColumn(null, List.of(header), null, ValueSource.Pick.FIRST)));
        Map<DeclaredTotal, ValueSource> totals = new EnumMap<>(DeclaredTotal.class);
        for (RawSheet labelled : book.sheets()) {
            if (labelled.hidden()) {
                continue;
            }
            String labelSheet = book.format() == FileFormat.XLSX ? labelled.name() : null;
            for (int row = 1; row <= labelled.lastRow(); row++) {
                if (labelled == sheet && row >= headerRow && (footerRow == 0 || row < footerRow)) {
                    continue;
                }
                List<RawCell> cells = labelled.cells(row);
                for (int i = 0; i < cells.size() - 1; i++) {
                    RawCell label = cells.get(i);
                    if (!label.isText()) {
                        continue;
                    }
                    String normalized = ArabicText.normalizeForMatch(label.text());
                    String labelText = ArabicText.canonicalize(label.text()).strip();
                    String labelColumn = Columns.letter(label.column());
                    String valueColumn = Columns.letter(cells.get(i + 1).column());
                    kl.statementLabels().forEach((field, synonyms) -> {
                        if (!statement.containsKey(field) && matches(synonyms, normalized)) {
                            statement.put(field, new ValueSource.LabeledValue(labelSheet, labelColumn, labelText,
                                    valueColumn));
                        }
                    });
                    kl.totalLabels().forEach((total, synonyms) -> {
                        if (!totals.containsKey(total) && matches(synonyms, normalized)) {
                            totals.put(total, new ValueSource.LabeledValue(labelSheet, labelColumn, labelText,
                                    valueColumn));
                        }
                    });
                }
            }
        }
        if (footerRow > 0) {
            for (Map.Entry<CanonicalField, Integer> entry : fieldColumns.entrySet()) {
                DeclaredTotal total = footerTotal(entry.getKey());
                String cell = sheet.text(footerRow, entry.getValue());
                if (cell == null) {
                    continue;
                }
                if (total != null && !totals.containsKey(total)) {
                    totals.put(total, new ValueSource.LabeledValue(sourceSheet, "A", footerLabel,
                            Columns.letter(entry.getValue())));
                } else if (entry.getKey() == CanonicalField.AWB && INTEGER.matcher(ArabicText.canonicalize(cell).strip())
                        .matches() && !totals.containsKey(DeclaredTotal.LINE_COUNT)) {
                    totals.put(DeclaredTotal.LINE_COUNT, new ValueSource.LabeledValue(sourceSheet, "A", footerLabel,
                            Columns.letter(entry.getValue())));
                }
            }
        }
        String stem = fileName == null ? "" : fileName;
        if (!statement.containsKey(StatementField.PERIOD_START) && !statement.containsKey(StatementField.PERIOD_END)
                && YEAR_MONTH.matcher(stem).find()) {
            statement.put(StatementField.PERIOD_START, new ValueSource.FileName(ValueSource.FileNamePart.MONTH_START));
            statement.put(StatementField.PERIOD_END, new ValueSource.FileName(ValueSource.FileNamePart.MONTH_END));
        }
        if (!statement.containsKey(StatementField.STATEMENT_REF) && kind != StatementKind.BANK) {
            statement.put(StatementField.STATEMENT_REF, new ValueSource.FileName(ValueSource.FileNamePart.STEM));
        }

        List<ColumnBinding> columns = new ArrayList<>();
        fieldHeaders.forEach((field, header) -> columns.add(new ColumnBinding(field, List.of(header), null, false)));
        CsvOptions csv = null;
        if (book.format() == FileFormat.CSV) {
            csv = new CsvOptions(CsvOptions.Encoding.AUTO, csvDelimiter);
        }
        TemplateDsl dsl = new TemplateDsl(TemplateDsl.VERSION, book.format(), csv,
                sheetName == null ? null : new TemplateDsl.SheetLocator(sheetName, null),
                new TemplateDsl.HeaderRows(headerRow, 1), new TemplateDsl.DataRows(firstData, end), columns, valueMaps,
                null, numbers, dates, null, null, filters, statement, totals);
        return TemplateDslRules.check(kind, dsl).isEmpty() ? new Draft(kind, dsl) : null;
    }

    /**
     * The value map of a code field over the texts a column prints: each known text with its canonical code. A text the
     * lexicon does not know is left out (the parse then reports it).
     */
    public static Map<String, String> valueMap(CanonicalField field, Iterable<String> printedTexts) {
        Map<String, String> known = lexicon().valueMaps().getOrDefault(field, Map.of());
        Map<String, String> map = new LinkedHashMap<>();
        for (String printed : printedTexts) {
            String code = known.get(ArabicText.normalizeForMatch(printed));
            if (code != null) {
                map.putIfAbsent(ArabicText.canonicalize(printed).strip(), code);
            }
        }
        return map;
    }

    private static DeclaredTotal footerTotal(CanonicalField field) {
        return switch (field) {
            case COD_AMOUNT -> DeclaredTotal.COD_TOTAL;
            case NET_AMOUNT -> DeclaredTotal.NET_TOTAL;
            case VAT -> DeclaredTotal.VAT_TOTAL;
            case DELIVERY_FEE -> DeclaredTotal.DELIVERY_FEE_TOTAL;
            case COD_FEE -> DeclaredTotal.COD_FEE_TOTAL;
            case RETURN_FEE -> DeclaredTotal.RETURN_FEE_TOTAL;
            case REFUSAL_FEE -> DeclaredTotal.REFUSAL_FEE_TOTAL;
            case WEIGHT_SURCHARGE -> DeclaredTotal.WEIGHT_SURCHARGE_TOTAL;
            case OTHER_FEE -> DeclaredTotal.OTHER_FEE_TOTAL;
            case DEBIT -> DeclaredTotal.DEBIT_TOTAL;
            case CREDIT -> DeclaredTotal.CREDIT_TOTAL;
            case CLAIMED_AMOUNT -> DeclaredTotal.CLAIMED_TOTAL;
            case ACCEPTED_AMOUNT -> DeclaredTotal.ACCEPTED_TOTAL;
            default -> null;
        };
    }

    private static boolean matches(List<String> synonyms, String normalized) {
        for (String synonym : synonyms) {
            if (ArabicText.normalizeForMatch(synonym).equals(normalized)) {
                return true;
            }
        }
        return false;
    }

    private static Lexicon lexicon() {
        Lexicon current = lexicon;
        if (current == null) {
            current = load();
            lexicon = current;
        }
        return current;
    }

    private static Lexicon load() {
        JsonNode root;
        try (InputStream in = Baseline.class.getClassLoader().getResourceAsStream(LEXICON_RESOURCE)) {
            if (in == null) {
                throw new IllegalStateException("Missing " + LEXICON_RESOURCE);
            }
            root = JsonMapper.builder().build().readTree(in);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        Set<String> ignored = new HashSet<>();
        root.get("ignoredHeaders").forEach(node -> ignored.add(ArabicText.normalizeForMatch(node.asString())));
        List<String> footers = new ArrayList<>();
        root.get("footerLabels").forEach(node -> footers.add(node.asString()));
        Map<StatementKind, KindLexicon> kinds = new LinkedHashMap<>();
        for (Map.Entry<String, JsonNode> kindEntry : root.get("kinds").properties()) {
            JsonNode section = kindEntry.getValue();
            Map<String, CanonicalField> fields = new LinkedHashMap<>();
            for (Map.Entry<String, JsonNode> field : section.get("fields").properties()) {
                CanonicalField canonical = CanonicalField.valueOf(field.getKey());
                field.getValue().forEach(s -> fields.putIfAbsent(ArabicText.normalizeForMatch(s.asString()), canonical));
            }
            Map<String, StatementField> statementColumns = new LinkedHashMap<>();
            for (Map.Entry<String, JsonNode> column : section.get("statementColumns").properties()) {
                StatementField statementField = StatementField.valueOf(column.getKey());
                column.getValue().forEach(s -> statementColumns.putIfAbsent(ArabicText.normalizeForMatch(s.asString()),
                        statementField));
            }
            Map<StatementField, List<String>> statementLabels = new EnumMap<>(StatementField.class);
            for (Map.Entry<String, JsonNode> label : section.get("statementLabels").properties()) {
                statementLabels.put(StatementField.valueOf(label.getKey()), strings(label.getValue()));
            }
            Map<DeclaredTotal, List<String>> totalLabels = new EnumMap<>(DeclaredTotal.class);
            for (Map.Entry<String, JsonNode> label : section.get("totalLabels").properties()) {
                totalLabels.put(DeclaredTotal.valueOf(label.getKey()), strings(label.getValue()));
            }
            kinds.put(StatementKind.valueOf(kindEntry.getKey()),
                    new KindLexicon(fields, statementColumns, statementLabels, totalLabels));
        }
        Map<CanonicalField, Map<String, String>> valueMaps = new EnumMap<>(CanonicalField.class);
        for (Map.Entry<String, JsonNode> map : root.get("valueMaps").properties()) {
            Map<String, String> codes = new LinkedHashMap<>();
            map.getValue().properties().forEach(entry ->
                    codes.put(ArabicText.normalizeForMatch(entry.getKey()), entry.getValue().asString()));
            valueMaps.put(CanonicalField.valueOf(map.getKey()), codes);
        }
        return new Lexicon(ignored, footers, kinds, valueMaps);
    }

    private static List<String> strings(JsonNode array) {
        List<String> values = new ArrayList<>();
        array.forEach(node -> values.add(node.asString()));
        return values;
    }

    /** The delimiter of a CSV file's first line, for a baseline CSV draft. */
    public static CsvOptions.Delimiter delimiter(byte[] bytes) {
        char delimiter = CsvFiles.detectDelimiter(TextFiles.firstLine(TextFiles.decode(bytes, null)));
        return switch (delimiter) {
            case ';' -> CsvOptions.Delimiter.SEMICOLON;
            case '\t' -> CsvOptions.Delimiter.TAB;
            case '|' -> CsvOptions.Delimiter.PIPE;
            default -> CsvOptions.Delimiter.COMMA;
        };
    }
}
