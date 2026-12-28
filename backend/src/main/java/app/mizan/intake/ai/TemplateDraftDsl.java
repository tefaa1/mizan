package app.mizan.intake.ai;

import app.mizan.intake.StatementKind;
import app.mizan.intake.ai.MaskedFile.Sheet;
import app.mizan.intake.ai.TemplateDraft.ColumnBinding;
import app.mizan.intake.ai.TemplateDraft.ConstantKind;
import app.mizan.intake.ai.TemplateDraft.ConstantSource;
import app.mizan.intake.ai.TemplateDraft.TargetField;
import app.mizan.intake.ai.TemplateDraft.TotalCell;
import app.mizan.intake.ai.TemplateDraft.TotalField;
import app.mizan.intake.ai.TemplateDraft.TotalsKind;
import app.mizan.intake.internal.parse.Baseline;
import app.mizan.intake.internal.read.Columns;
import app.mizan.intake.internal.read.RawSheet;
import app.mizan.intake.internal.template.CanonicalField;
import app.mizan.intake.internal.template.DeclaredTotal;
import app.mizan.intake.internal.template.FileFormat;
import app.mizan.intake.internal.template.RowFilter;
import app.mizan.intake.internal.template.StatementField;
import app.mizan.intake.internal.template.TemplateDsl;
import app.mizan.intake.internal.template.ValueSource;
import app.mizan.platform.text.ArabicText;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Turns a draft that passed A1-A7 into the R1 DSL. Java adds what the model is not asked for: the value maps of status
 * columns (the baseline lexicon over the texts the file prints), the statement ref from the file name when the file has
 * none (as the baseline does), and the row filters.
 */
final class TemplateDraftDsl {

    private TemplateDraftDsl() {
    }

    static TemplateDsl convert(TemplateDraft draft, MaskedFile file, StatementKind kind,
            Map<TargetField, Integer> columns, byte[] bytes) {
        FileFormat format = file.book().format();
        boolean xlsx = format == FileFormat.XLSX;
        Sheet data = file.sheet(draft.sheetName());
        String dataName = xlsx ? data.raw().name() : null;

        List<RowFilter> filters = new ArrayList<>();
        filters.add(new RowFilter.SkipBlank());
        for (String label : draft.skipRowsWithLabel()) {
            filters.add(new RowFilter.SkipLabel(columnOf(data.raw(), draft.dataStartRow(), label), List.of(label)));
        }
        Map<StatementField, ValueSource> statement = new EnumMap<>(StatementField.class);
        Map<DeclaredTotal, ValueSource> totals = new EnumMap<>(DeclaredTotal.class);
        int lastRow = data.raw().lastRow();
        if (draft.totals().kind() != TotalsKind.NONE) {
            Sheet sheet = draft.totals().sheetName().isBlank() ? data : file.sheet(draft.totals().sheetName());
            String sheetName = xlsx ? sheet.raw().name() : null;
            for (TotalCell total : draft.totals().cells()) {
                Columns.CellRef ref = Columns.CellRef.parse(total.cell().strip().toUpperCase(java.util.Locale.ROOT));
                Columns.CellRef label = TemplateDraftValidators.labelCell(sheet, ref, total.labelQuote());
                boolean movable = label.row() == ref.row()
                        && firstRow(sheet.raw(), label.column(), total.labelQuote()) == ref.row();
                ValueSource source = movable
                        ? new ValueSource.LabeledValue(sheetName, Columns.letter(label.column()), total.labelQuote(),
                                Columns.letter(ref.column()))
                        : new ValueSource.Cell(sheetName, ref.toString());
                if (total.field() == TotalField.OPENING_BALANCE || total.field() == TotalField.CLOSING_BALANCE) {
                    statement.put(StatementField.valueOf(total.field().name()), source);
                } else {
                    totals.put(DeclaredTotal.valueOf(total.field().name()), source);
                }
                if (draft.totals().kind() == TotalsKind.FOOTER_ROW && filters.stream()
                        .noneMatch(RowFilter.StopAtLabel.class::isInstance)) {
                    filters.add(new RowFilter.StopAtLabel(Columns.letter(label.column()), List.of(total.labelQuote())));
                    lastRow = ref.row() - 1;
                }
            }
        }
        put(statement, StatementField.STATEMENT_REF, draft.statementRef(), dataName, xlsx,
                ValueSource.FileNamePart.STEM);
        put(statement, StatementField.PERIOD_START, draft.periodStart(), dataName, xlsx,
                ValueSource.FileNamePart.MONTH_START);
        put(statement, StatementField.PERIOD_END, draft.periodEnd(), dataName, xlsx,
                ValueSource.FileNamePart.MONTH_END);
        statement.putIfAbsent(StatementField.STATEMENT_REF, new ValueSource.FileName(ValueSource.FileNamePart.STEM));

        List<TemplateDsl.ColumnBinding> bindings = new ArrayList<>();
        Map<CanonicalField, Map<String, String>> valueMaps = new EnumMap<>(CanonicalField.class);
        for (ColumnBinding binding : draft.columns()) {
            if (binding.field() == TargetField.IGNORE) {
                continue;
            }
            CanonicalField field = CanonicalField.valueOf(binding.field().name());
            bindings.add(new TemplateDsl.ColumnBinding(field, TemplateDraftValidators.path(binding), null, false));
            if (field == CanonicalField.STATUS || field == CanonicalField.RETURN_REASON) {
                Set<String> printed = new LinkedHashSet<>();
                for (int row = draft.dataStartRow(); row <= lastRow; row++) {
                    String text = data.raw().text(row, columns.get(binding.field()));
                    if (text != null) {
                        printed.add(text);
                    }
                }
                Map<String, String> map = Baseline.valueMap(field, printed);
                if (!map.isEmpty()) {
                    valueMaps.put(field, map);
                }
            }
        }
        return new TemplateDsl(TemplateDsl.VERSION, format,
                xlsx ? null : new TemplateDsl.CsvOptions(null, Baseline.delimiter(bytes)),
                xlsx ? new TemplateDsl.SheetLocator(dataName, null) : null,
                new TemplateDsl.HeaderRows(draft.headerFirstRow(), draft.headerLastRow() - draft.headerFirstRow() + 1),
                new TemplateDsl.DataRows(draft.dataStartRow(), TemplateDsl.DataRows.End.LAST_ROW), bindings, valueMaps,
                null, TemplateDraftValidators.numbers(draft), draft.dateFormat(), null, null, filters, statement,
                totals);
    }

    private static void put(Map<StatementField, ValueSource> statement, StatementField field, ConstantSource source,
            String dataSheet, boolean xlsx, ValueSource.FileNamePart part) {
        if (source.kind() == ConstantKind.CELL) {
            statement.put(field, new ValueSource.Cell(!xlsx ? null : source.sheetName().isBlank() ? dataSheet
                    : source.sheetName(), source.cell().strip().toUpperCase(java.util.Locale.ROOT)));
        } else if (source.kind() == ConstantKind.FILE_NAME) {
            statement.put(field, new ValueSource.FileName(part));
        }
    }

    /** The first row whose cell in {@code column} equals the label, as {@code LABELED_VALUE} finds it. */
    private static int firstRow(RawSheet sheet, int column, String label) {
        String wanted = ArabicText.normalizeForMatch(label);
        for (int row = 1; row <= sheet.lastRow(); row++) {
            String text = sheet.text(row, column);
            if (text != null && ArabicText.normalizeForMatch(text).equals(wanted)) {
                return row;
            }
        }
        return 0;
    }

    private static String columnOf(RawSheet sheet, int fromRow, String label) {
        String wanted = ArabicText.normalizeForMatch(label);
        for (int row = fromRow; row <= sheet.lastRow(); row++) {
            for (int column = 0; column < sheet.columnCount(); column++) {
                String text = sheet.text(row, column);
                if (text != null && ArabicText.normalizeForMatch(text).equals(wanted)) {
                    return Columns.letter(column);
                }
            }
        }
        return "A";
    }
}
