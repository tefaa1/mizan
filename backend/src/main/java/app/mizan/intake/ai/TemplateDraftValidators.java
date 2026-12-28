package app.mizan.intake.ai;

import app.mizan.intake.StatementKind;
import app.mizan.intake.ai.MaskedFile.Cell;
import app.mizan.intake.ai.MaskedFile.Sheet;
import app.mizan.intake.ai.TemplateDraft.ColumnBinding;
import app.mizan.intake.ai.TemplateDraft.ConstantKind;
import app.mizan.intake.ai.TemplateDraft.ConstantSource;
import app.mizan.intake.ai.TemplateDraft.TargetField;
import app.mizan.intake.ai.TemplateDraft.TotalCell;
import app.mizan.intake.ai.TemplateDraft.TotalsKind;
import app.mizan.intake.internal.parse.Baseline;
import app.mizan.intake.internal.parse.DateReader;
import app.mizan.intake.internal.parse.LayoutFingerprint;
import app.mizan.intake.internal.parse.NumberReader;
import app.mizan.intake.internal.read.Columns;
import app.mizan.intake.internal.read.RawCell;
import app.mizan.intake.internal.template.CanonicalField;
import app.mizan.intake.internal.template.TemplateDsl.NumberFormat;
import app.mizan.intake.internal.template.TemplateDsl.NumberFormat.DigitSet;
import app.mizan.intake.internal.template.TemplateDsl.NumberFormat.SignConvention;
import app.mizan.intake.internal.template.ValueType;
import app.mizan.platform.text.ArabicText;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A1-A7 of r3.md 4.4: checks a draft against the masked copy of the file, in order. Every check runs, except that a
 * wrong structure (A1, A2) ends the run and a binding that failed is not checked again. "Verbatim" means equal after
 * {@code ArabicText.canonicalize}.
 */
final class TemplateDraftValidators {

    /**
     * Why something was refused; goes to the trace and, on turn 1, into the repair prompt.
     *
     * @param subject        the field, sheet or setting
     * @param offendingValue a masked quote or a cell reference, may be null
     */
    record Failure(String validator, String reason, String subject, Map<String, Object> params,
            String offendingValue) {
    }

    /** One validator's outcome. */
    record Verdict(String name, List<Failure> failures) {

        boolean passed() {
            return failures.isEmpty();
        }
    }

    /**
     * The verdicts, and what the converter needs when all passed.
     *
     * @param columns the resolved zero-based column of each bound field
     */
    record Checked(List<Verdict> verdicts, StatementKind kind, Map<TargetField, Integer> columns) {

        boolean passed() {
            return verdicts.stream().allMatch(Verdict::passed);
        }
    }

    private static final Set<TargetField> FEES = EnumSet.of(TargetField.DELIVERY_FEE, TargetField.COD_FEE,
            TargetField.RETURN_FEE, TargetField.REFUSAL_FEE, TargetField.WEIGHT_SURCHARGE, TargetField.OTHER_FEE);
    private static final Set<TargetField> CODES = EnumSet.of(TargetField.STATUS, TargetField.RETURN_REASON);

    /** Enough unreadable cells of one column to show the pattern to the reader and to the repair turn. */
    private static final int MAX_CELLS_PER_FIELD = 5;

    private final TemplateDraft draft;
    private final MaskedFile file;
    private final StatementKind kind;
    private final List<Verdict> verdicts = new ArrayList<>();
    private final Map<TargetField, Integer> columns = new EnumMap<>(TargetField.class);
    private List<Failure> failures = new ArrayList<>();
    private Sheet data;

    private TemplateDraftValidators(TemplateDraft draft, MaskedFile file, StatementKind hint) {
        this.draft = draft;
        this.file = file;
        this.kind = kindOf(draft, hint);
    }

    static Checked check(TemplateDraft draft, MaskedFile file, StatementKind hint) {
        TemplateDraftValidators v = new TemplateDraftValidators(draft, file, hint);
        v.run();
        return new Checked(List.copyOf(v.verdicts), v.kind, v.columns);
    }

    /** The upload's kind, else what the bound columns look like. */
    static StatementKind kindOf(TemplateDraft draft, StatementKind hint) {
        if (hint != null) {
            return hint;
        }
        return draft.columns().stream().map(ColumnBinding::field).anyMatch(EnumSet.of(TargetField.BOOKING_DATE,
                TargetField.VALUE_DATE, TargetField.DEBIT, TargetField.CREDIT, TargetField.BALANCE_AFTER)::contains)
                ? StatementKind.BANK : StatementKind.REMITTANCE;
    }

    private void run() {
        schemaRanges();
        end("schema_ranges");
        sheetExists();
        end("sheet_exists");
        if (verdicts.stream().anyMatch(v -> !v.passed())) {
            return;
        }
        headersVerbatim();
        end("headers_verbatim");
        samplesVerbatim();
        end("samples_verbatim");
        samplesParse();
        end("samples_parse");
        requiredFields();
        end("required_fields");
        totalsLocated();
        end("totals_located");
    }

    private void end(String name) {
        verdicts.add(new Verdict(name, List.copyOf(failures)));
        failures = new ArrayList<>();
    }

    private void fail(String validator, String reason, String subject, String offending, Object... params) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < params.length; i += 2) {
            map.put((String) params[i], params[i + 1]);
        }
        failures.add(new Failure(validator, reason, subject, map, offending));
    }

    // A1
    private void schemaRanges() {
        int first = draft.headerFirstRow();
        int last = draft.headerLastRow();
        if (first < 1 || last < first || last > first + 1 || last > 11) {
            fail("schema_ranges", "header_rows_out_of_range", "header", null, "headerFirstRow", first,
                    "headerLastRow", last);
        } else if (draft.dataStartRow() <= last || draft.dataStartRow() > last + 3) {
            fail("schema_ranges", "data_start_out_of_range", "data", null, "headerLastRow", last, "dataStartRow",
                    draft.dataStartRow());
        }
        if (draft.decimalSeparator().symbol() == draft.thousandsSeparator().symbol()) {
            fail("schema_ranges", "separators_conflict", "numbers", null, "decimalSeparator",
                    draft.decimalSeparator().name(), "thousandsSeparator", draft.thousandsSeparator().name());
        }
        for (ColumnBinding binding : draft.columns()) {
            if (binding.field() != TargetField.IGNORE && (binding.headerPath().isEmpty()
                    || binding.headerPath().size() > 2 || binding.headerPath().stream().anyMatch(String::isBlank))) {
                fail("schema_ranges", "header_not_found", binding.field().name(), null, "headerPath",
                        binding.headerPath());
            }
        }
    }

    // A2
    private void sheetExists() {
        data = file.sheet(draft.sheetName());
        if (data == null) {
            fail("sheet_exists", "sheet_not_found", "data", draft.sheetName(), "sheet", draft.sheetName());
        }
        if (draft.totals().kind() != TotalsKind.NONE && sheetOr(draft.totals().sheetName()) == null) {
            fail("sheet_exists", "sheet_not_found", "totals", draft.totals().sheetName(), "sheet",
                    draft.totals().sheetName());
        }
    }

    private Sheet sheetOr(String name) {
        return name.isBlank() ? data : file.sheet(name);
    }

    // A3
    private void headersVerbatim() {
        int first = draft.headerFirstRow();
        int count = draft.headerLastRow() - first + 1;
        Map<Integer, TargetField> taken = new HashMap<>();
        for (ColumnBinding binding : draft.columns()) {
            TargetField field = binding.field();
            if (field == TargetField.IGNORE) {
                continue;
            }
            List<String> wanted = path(binding);
            List<Integer> exact = new ArrayList<>();
            int similar = 0;
            for (int c = 0; c < data.raw().columnCount(); c++) {
                List<String> path = LayoutFingerprint.headerPath(data.raw(), first, count, c);
                exact.addAll(path.equals(wanted) ? List.of(c) : List.of());
                similar += normalized(path).equals(normalized(wanted)) ? 1 : 0;
            }
            if (exact.isEmpty()) {
                fail("headers_verbatim", "header_not_found", field.name(), String.join(" / ", binding.headerPath()),
                        "headerPath", binding.headerPath());
            } else if (exact.size() > 1 || similar > 1) {
                fail("headers_verbatim", "header_ambiguous", field.name(), String.join(" / ", binding.headerPath()),
                        "headerPath", binding.headerPath(), "columns", exact.stream().map(Columns::letter).toList());
            } else if (taken.containsKey(exact.getFirst()) || columns.containsKey(field)) {
                fail("headers_verbatim", "column_bound_twice", field.name(), Columns.letter(exact.getFirst()),
                        "column", Columns.letter(exact.getFirst()), "otherField",
                        taken.getOrDefault(exact.getFirst(), field).name());
            } else {
                taken.put(exact.getFirst(), field);
                columns.put(field, exact.getFirst());
            }
        }
    }

    /** The canonical header path; a header merged over both rows counts once, as the parser reads it. */
    static List<String> path(ColumnBinding binding) {
        List<String> path = new ArrayList<>();
        for (String text : binding.headerPath()) {
            String canonical = MaskedFile.canonical(text);
            if (path.isEmpty() || !path.getLast().equals(canonical)) {
                path.add(canonical);
            }
        }
        return path;
    }

    private static List<String> normalized(List<String> path) {
        return path.stream().map(ArabicText::normalizeForMatch).toList();
    }

    // A4
    private void samplesVerbatim() {
        for (ColumnBinding binding : draft.columns()) {
            Integer column = columns.get(binding.field());
            if (binding.field() == TargetField.IGNORE || column == null) {
                continue;
            }
            Columns.CellRef ref = ref(binding.sampleCell());
            Cell cell = ref == null ? null : data.cell(ref.row(), ref.column());
            if (cell == null || ref.column() != column || ref.row() < draft.dataStartRow()
                    || !same(cell.text(), binding.sampleQuote())) {
                fail("samples_verbatim", "sample_mismatch", binding.field().name(), binding.sampleQuote(), "cell",
                        binding.sampleCell(), "column", Columns.letter(column));
                columns.remove(binding.field());
            }
        }
    }

    private static boolean same(String cell, String quote) {
        return !quote.isBlank() && MaskedFile.canonical(cell).equals(MaskedFile.canonical(quote));
    }

    private static Columns.CellRef ref(String reference) {
        try {
            return Columns.CellRef.parse(reference.strip().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    // A5
    private void samplesParse() {
        if (draft.decimalSeparator().symbol() == draft.thousandsSeparator().symbol()) {
            return;
        }
        NumberFormat numbers = numbers(draft);
        List<Integer> rows = dataRows();
        for (Map.Entry<TargetField, Integer> bound : columns.entrySet()) {
            TargetField field = bound.getKey();
            ValueType type = CanonicalField.valueOf(field.name()).type();
            Set<String> reported = new java.util.HashSet<>();
            for (int row : rows) {
                RawCell raw = data.raw().cell(row, bound.getValue());
                Cell cell = data.cell(row, bound.getValue());
                if (raw == null || cell == null) {
                    continue;
                }
                String rule = null;
                if (type == ValueType.AMOUNT || type == ValueType.DECIMAL) {
                    rule = brokenNumberRule(raw, numbers, type == ValueType.AMOUNT);
                } else if (type == ValueType.DATE) {
                    rule = DateReader.read(raw, draft.dateFormat(), file.book().date1904()) == null
                            ? draft.dateFormat().name() : null;
                } else if (CODES.contains(field)) {
                    rule = Baseline.valueMap(CanonicalField.valueOf(field.name()), List.of(raw.text())).isEmpty()
                            ? "KNOWN_" + field.name() : null;
                }
                if (rule != null && reported.size() < MAX_CELLS_PER_FIELD && reported.add(cell.text())) {
                    fail("samples_parse", "sample_unparseable", field.name(), cell.text(), "cell",
                            Columns.letter(bound.getValue()) + row, "quote", cell.text(), "rule", rule);
                }
            }
        }
    }

    /** The setting that keeps the cell from reading as a number, or null when it reads. */
    private static String brokenNumberRule(RawCell cell, NumberFormat format, boolean amount) {
        try {
            java.math.BigDecimal value = NumberReader.read(cell, format);
            if (amount) {
                NumberReader.toMinor(value, 3, !cell.isText());
            }
            return null;
        } catch (NumberReader.NumberProblem e) {
            String text = MaskedFile.canonical(cell.text());
            if ((text.startsWith("(") && format.sign() != SignConvention.PARENTHESES)
                    || (text.endsWith("-") && format.sign() != SignConvention.TRAILING_MINUS)) {
                return format.sign().name();
            }
            boolean arabic = cell.text().codePoints().anyMatch(c -> (c >= '٠' && c <= '٩') || (c >= '۰' && c <= '۹'));
            if ((arabic && format.digits() == DigitSet.LATIN) || (!arabic && format.digits() == DigitSet.ARABIC_INDIC)) {
                return format.digits().name();
            }
            return format.decimalSeparator() + "/" + format.thousandsSeparator();
        }
    }

    static NumberFormat numbers(TemplateDraft draft) {
        return new NumberFormat(draft.digitSet(), draft.decimalSeparator(), draft.thousandsSeparator(),
                draft.signConvention());
    }

    /** The sampled rows that the template would read as lines. */
    private List<Integer> dataRows() {
        int footer = footerRow();
        List<Integer> rows = new ArrayList<>();
        for (int row : data.rows().keySet()) {
            if (row >= draft.dataStartRow() && (footer == 0 || row < footer) && !skipped(row)) {
                rows.add(row);
            }
        }
        return rows;
    }

    private boolean skipped(int row) {
        return data.rows().get(row).values().stream().anyMatch(cell -> draft.skipRowsWithLabel().stream()
                .anyMatch(label -> same(cell.text(), label)));
    }

    /** The row of a FOOTER_ROW's cells, 0 when there is none. */
    private int footerRow() {
        if (draft.totals().kind() != TotalsKind.FOOTER_ROW || draft.totals().cells().isEmpty()) {
            return 0;
        }
        Columns.CellRef ref = ref(draft.totals().cells().getFirst().cell());
        return ref == null ? 0 : ref.row();
    }

    // A6
    private void requiredFields() {
        Set<TargetField> bound = EnumSet.noneOf(TargetField.class);
        draft.columns().forEach(binding -> bound.add(binding.field()));
        for (TargetField field : bound) {
            if (field != TargetField.IGNORE && !CanonicalField.valueOf(field.name()).appliesTo(kind)) {
                missing(field.name(), "not a field of " + kind);
            }
        }
        if (kind == StatementKind.BANK) {
            if (!bound.contains(TargetField.BOOKING_DATE) && !bound.contains(TargetField.VALUE_DATE)) {
                missing("BOOKING_DATE", "a date");
            }
            if (!bound.contains(TargetField.DESCRIPTION)) {
                missing("DESCRIPTION", "the narration");
            }
            boolean split = bound.contains(TargetField.DEBIT) && bound.contains(TargetField.CREDIT);
            if (split == bound.contains(TargetField.AMOUNT)
                    || split != (draft.signConvention() == SignConvention.DEBIT_CREDIT)) {
                missing("AMOUNT", "AMOUNT, or DEBIT and CREDIT with the DEBIT_CREDIT sign convention");
            }
        } else {
            if (!bound.contains(TargetField.AWB)) {
                missing("AWB", "the shipment number");
            }
            if (!bound.contains(TargetField.COD_AMOUNT)) {
                missing("COD_AMOUNT", "the collected amount");
            }
            if (!bound.contains(TargetField.NET_AMOUNT) && bound.stream().noneMatch(FEES::contains)) {
                missing("NET_AMOUNT", "the net amount or the fees");
            }
        }
    }

    private void missing(String field, String needed) {
        fail("required_fields", "required_field_missing", field, null, "field", field, "needed", needed);
    }

    // A7
    private void totalsLocated() {
        if (draft.totals().kind() != TotalsKind.NONE) {
            Sheet sheet = sheetOr(draft.totals().sheetName());
            for (TotalCell total : draft.totals().cells()) {
                Columns.CellRef ref = ref(total.cell());
                Cell cell = ref == null ? null : sheet.cell(ref.row(), ref.column());
                RawCell raw = cell == null ? null : sheet.raw().cell(ref.row(), ref.column());
                if (raw == null || (raw.isText() && !NumberReader.looksNumeric(raw.text()))) {
                    fail("totals_located", "total_cell_not_numeric", total.field().name(),
                            cell == null ? total.cell() : cell.text(), "cell", total.cell());
                } else if (labelCell(sheet, ref, total.labelQuote()) == null) {
                    fail("totals_located", "total_label_not_found", total.field().name(), total.labelQuote(), "cell",
                            total.cell(), "label", total.labelQuote());
                } else if (draft.totals().kind() == TotalsKind.FOOTER_ROW && ref.row() != footerRow()) {
                    fail("totals_located", "total_label_not_found", total.field().name(), total.cell(), "cell",
                            total.cell(), "footerRow", footerRow());
                }
            }
        }
        for (String label : draft.skipRowsWithLabel()) {
            if (data.rows().tailMap(draft.dataStartRow()).values().stream().flatMap(row -> row.values().stream())
                    .noneMatch(cell -> same(cell.text(), label))) {
                fail("totals_located", "constant_not_found", "skipRowsWithLabel", label, "quote", label);
            }
        }
        constant("statementRef", draft.statementRef());
        constant("periodStart", draft.periodStart());
        constant("periodEnd", draft.periodEnd());
    }

    private void constant(String subject, ConstantSource source) {
        if (source.kind() != ConstantKind.CELL) {
            return;
        }
        Sheet sheet = sheetOr(source.sheetName());
        Columns.CellRef ref = ref(source.cell());
        Cell cell = sheet == null || ref == null ? null : sheet.cell(ref.row(), ref.column());
        if (cell == null || !same(cell.text(), source.quote())) {
            fail("totals_located", "constant_not_found", subject, source.quote(), "cell", source.cell(), "quote",
                    source.quote());
        }
    }

    /** The cell that holds {@code label}: in the row of {@code ref}, or right above it. Null when there is none. */
    static Columns.CellRef labelCell(Sheet sheet, Columns.CellRef ref, String label) {
        var row = sheet.rows().get(ref.row());
        for (int column : row == null ? Set.<Integer>of() : row.keySet()) {
            if (column != ref.column() && same(sheet.cell(ref.row(), column).text(), label)) {
                return new Columns.CellRef(ref.row(), column);
            }
        }
        Cell above = sheet.cell(ref.row() - 1, ref.column());
        return above != null && same(above.text(), label) ? new Columns.CellRef(ref.row() - 1, ref.column()) : null;
    }
}
