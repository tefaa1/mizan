package app.mizan.intake.internal.parse;

import app.mizan.intake.AdjustmentKind;
import app.mizan.intake.BankLine;
import app.mizan.intake.CanonicalLine;
import app.mizan.intake.CourierResponseLine;
import app.mizan.intake.FeeType;
import app.mizan.intake.LineType;
import app.mizan.intake.OpenItemType;
import app.mizan.intake.OpeningItemLine;
import app.mizan.intake.OpeningTbLine;
import app.mizan.intake.RemittanceLine;
import app.mizan.intake.RemittanceStatus;
import app.mizan.intake.ResponseDecision;
import app.mizan.intake.ReturnReason;
import app.mizan.intake.StatementKind;
import app.mizan.intake.internal.parse.ParseResult.Context;
import app.mizan.intake.internal.parse.ParseResult.ParsedLine;
import app.mizan.intake.internal.parse.ParseResult.StatementValues;
import app.mizan.intake.internal.read.Columns;
import app.mizan.intake.internal.read.Mt940;
import app.mizan.intake.internal.read.RawBook;
import app.mizan.intake.internal.read.RawCell;
import app.mizan.intake.internal.read.RawSheet;
import app.mizan.intake.internal.template.CanonicalField;
import app.mizan.intake.internal.template.DeclaredTotal;
import app.mizan.intake.internal.template.FileFormat;
import app.mizan.intake.internal.template.RowFilter;
import app.mizan.intake.internal.template.StatementField;
import app.mizan.intake.internal.template.TemplateDsl;
import app.mizan.intake.internal.template.TemplateDsl.ColumnBinding;
import app.mizan.intake.internal.template.TemplateDsl.DataRows;
import app.mizan.intake.internal.template.TemplateDslRules;
import app.mizan.intake.internal.template.ValueSource;
import app.mizan.intake.internal.template.ValueType;
import app.mizan.intake.internal.template.WeightUnit;
import app.mizan.intake.web.ImportFileDtos.RowErrorView;
import app.mizan.platform.money.Currencies;
import app.mizan.platform.text.ArabicText;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads a file into canonical lines with a template (docs/spec/intake.md 6.2-6.6): finds the bound columns by their
 * header paths, walks the data region through the row filters, reads every field by its value type, builds the
 * kind's canonical line, then reads and derives the statement values and the declared totals. Every problem is a row
 * error (D10: any error rejects the file); nothing is thrown for content.
 */
public final class TemplateParser {

    private static final Pattern YEAR_MONTH = Pattern.compile("(?<![0-9])([0-9]{4})-([0-9]{2})(?![0-9])");
    private static final Pattern ISO_DATE = Pattern.compile("(?<![0-9])([0-9]{4}-[0-9]{2}-[0-9]{2})(?![0-9])");

    private static final Map<CanonicalField, FeeType> FEES = new EnumMap<>(Map.of(
            CanonicalField.DELIVERY_FEE, FeeType.DELIVERY,
            CanonicalField.COD_FEE, FeeType.COD_COLLECTION,
            CanonicalField.RETURN_FEE, FeeType.RETURN,
            CanonicalField.REFUSAL_FEE, FeeType.REFUSAL,
            CanonicalField.WEIGHT_SURCHARGE, FeeType.WEIGHT_SURCHARGE,
            CanonicalField.OTHER_FEE, FeeType.OTHER));

    private final TemplateDsl dsl;
    private final StatementKind kind;
    private final RawBook book;
    private final Context context;
    private final List<RowErrorView> errors = new ArrayList<>();
    private final List<String> warnings = new ArrayList<>();
    private RawSheet sheet;
    private final Map<CanonicalField, Integer> columns = new EnumMap<>(CanonicalField.class);
    private final List<Integer> dataRows = new ArrayList<>();
    private String currency;
    private int scale;

    private TemplateParser(TemplateDsl dsl, StatementKind kind, RawBook book, Context context) {
        this.dsl = dsl;
        this.kind = kind;
        this.book = book;
        this.context = context;
    }

    /** Parses {@code book} with {@code dsl} for {@code kind}. */
    public static ParseResult parse(TemplateDsl dsl, StatementKind kind, RawBook book, Context context) {
        TemplateParser parser = new TemplateParser(dsl, kind, book, context);
        return dsl.format() == FileFormat.MT940 || dsl.format() == FileFormat.CAMT053 ? parser.mt940() : parser.table();
    }

    // --- MT940 ----------------------------------------------------------------------------------------------------

    private ParseResult mt940() {
        Mt940.Statement statement = book.mt940();
        if (book.format() != dsl.format() || statement == null) {
            errors.add(error(0, null, null, "format_mismatch", "The template reads " + dsl.format() + " but the file is "
                    + book.format()));
            return result(List.of(), empty(), Map.of());
        }
        currency = dsl.currency() != null ? dsl.currency() : statement.opening().currency();
        if (!Currencies.isSupported(currency)) {
            errors.add(error(0, null, null, "statement_value_missing", "Unsupported currency " + currency));
            return result(List.of(), empty(), Map.of());
        }
        scale = Currencies.minorUnits(currency);
        List<ParsedLine> lines = new ArrayList<>();
        for (Mt940.Entry entry : statement.entries()) {
            try {
                long amount = NumberReader.toMinor(entry.amount(), scale, false);
                if (amount == 0) {
                    errors.add(error(entry.ordinal(), null, CanonicalField.AMOUNT, "zero_amount", "A bank line of 0"));
                    continue;
                }
                lines.add(new ParsedLine(new BankLine(lines.size() + 1, entry.bookingDate(), entry.valueDate(), currency,
                        amount, canonical(entry.narration()), canonical(entry.customerRef()),
                        canonical(entry.bankRef()), entry.transactionCode(), null), entry.ordinal()));
            } catch (NumberReader.NumberProblem e) {
                errors.add(error(entry.ordinal(), null, CanonicalField.AMOUNT, e.code(), e.getMessage()));
            } catch (IllegalArgumentException e) {
                errors.add(error(entry.ordinal(), null, null, "line_invalid", e.getMessage()));
            }
        }
        Long opening = minorOrError(statement.opening().amount(), "OPENING_BALANCE");
        Long closing = minorOrError(statement.closing().amount(), "CLOSING_BALANCE");
        LocalDate openingDate = statement.opening().date();
        LocalDate closingDate = statement.closing().date();
        // :60F: is the balance at the end of its date: the statement covers the next day through the :62F: date
        LocalDate start = openingDate.isBefore(closingDate) ? openingDate.plusDays(1) : openingDate;
        StatementValues values = new StatementValues(statement.reference(), closingDate, start, closingDate,
                canonical(statement.accountRef()), currency, opening, closing, null);
        return result(lines, values, Map.of());
    }

    private Long minorOrError(BigDecimal amount, String what) {
        try {
            return NumberReader.toMinor(amount, scale, false);
        } catch (NumberReader.NumberProblem e) {
            errors.add(error(0, null, null, "statement_value_missing", what + ": " + e.getMessage()));
            return null;
        }
    }

    // --- CSV and XLSX -------------------------------------------------------------------------------------------------

    private ParseResult table() {
        if (book.format() != dsl.format()) {
            errors.add(error(0, null, null, "format_mismatch",
                    "The template reads " + dsl.format() + " but the file is " + book.format()));
            return result(List.of(), empty(), Map.of());
        }
        sheet = dataSheet();
        if (sheet == null) {
            errors.add(error(0, null, null, "sheet_not_found", "The workbook has no sheet "
                    + (dsl.sheet().name() != null ? "'" + dsl.sheet().name() + "'" : "#" + dsl.sheet().position())));
            return result(List.of(), empty(), Map.of());
        }
        bindColumns();
        if (!errors.isEmpty()) {
            return result(List.of(), empty(), Map.of());
        }
        selectDataRows();
        currency = statementCurrency();
        if (currency == null) {
            return result(List.of(), empty(), Map.of());
        }
        scale = Currencies.minorUnits(currency);
        List<ParsedLine> lines = new ArrayList<>();
        for (int row : dataRows) {
            CanonicalLine line = line(row, lines.size() + 1);
            if (line != null) {
                lines.add(new ParsedLine(line, row));
            }
        }
        StatementValues values = statementValues(lines);
        Map<DeclaredTotal, Long> declared = declaredTotals();
        return result(lines, values, declared);
    }

    private RawSheet dataSheet() {
        if (dsl.sheet() == null) {
            return book.sheetAt(1);
        }
        return dsl.sheet().name() != null ? book.sheet(dsl.sheet().name()) : book.sheetAt(dsl.sheet().position());
    }

    private RawSheet sheetNamed(String name) {
        return name == null ? sheet : book.sheet(name);
    }

    private void bindColumns() {
        TemplateDsl.HeaderRows header = dsl.header();
        int width = Math.max(sheet.columnCount(), 1);
        for (ColumnBinding binding : dsl.columns()) {
            Integer column = null;
            if (binding.column() != null) {
                column = Columns.index(binding.column());
            } else {
                List<String> wanted = binding.header().stream().map(ArabicText::normalizeForMatch).toList();
                for (int c = 0; c < width; c++) {
                    List<String> path = LayoutFingerprint.headerPath(sheet, header.firstRow(), header.rowCount(), c)
                            .stream().map(ArabicText::normalizeForMatch).toList();
                    if (path.equals(wanted)) {
                        if (column == null) {
                            column = c;
                        } else {
                            warnings.add("Two columns are headed " + binding.header() + " (" + Columns.letter(column)
                                    + " and " + Columns.letter(c) + "); " + Columns.letter(column) + " is used");
                        }
                    }
                }
            }
            if (column != null) {
                columns.put(binding.field(), column);
            } else if (!binding.optional()) {
                errors.add(error(header.lastRow(), null, binding.field(), "header_missing",
                        "No column is headed " + binding.header() + " in rows " + header.firstRow() + "-"
                                + header.lastRow()));
            }
        }
    }

    private void selectDataRows() {
        Set<Integer> labeledRows = new HashSet<>();
        List<ValueSource> sources = new ArrayList<>(dsl.statement().values());
        sources.addAll(dsl.totals().values());
        for (ValueSource source : sources) {
            if (source instanceof ValueSource.LabeledValue labeled && sheetNamed(labeled.sheet()) == sheet) {
                int row = labeledRow(sheet, labeled);
                if (row > 0) {
                    labeledRows.add(row);
                }
            }
        }
        int first = dsl.data().firstRow();
        int last = sheet.lastRow();
        if (dsl.data().end() == DataRows.End.FIRST_BLANK_ROW) {
            int row = first;
            while (row <= last && !sheet.isBlank(row)) {
                row++;
            }
            last = row - 1;
        }
        boolean skipBlank = false;
        for (RowFilter filter : dsl.rowFilters()) {
            if (filter instanceof RowFilter.SkipBlank) {
                skipBlank = true;
            }
        }
        rows:
        for (int row = first; row <= last; row++) {
            for (RowFilter filter : dsl.rowFilters()) {
                if (filter instanceof RowFilter.StopAtLabel stop && labelMatches(row, stop.column(), stop.labels())) {
                    break rows;
                }
                if (filter instanceof RowFilter.SkipLabel skip && labelMatches(row, skip.column(), skip.labels())) {
                    continue rows;
                }
            }
            if (sheet.isBlank(row) && skipBlank) {
                continue;
            }
            if (labeledRows.contains(row)) {
                continue;
            }
            dataRows.add(row);
        }
    }

    private boolean labelMatches(int row, String column, List<String> labels) {
        String text = sheet.text(row, Columns.index(column));
        if (text == null) {
            return false;
        }
        String normalized = ArabicText.normalizeForMatch(text);
        for (String label : labels) {
            if (normalized.equals(ArabicText.normalizeForMatch(label))) {
                return true;
            }
        }
        return false;
    }

    private static int labeledRow(RawSheet sheet, ValueSource.LabeledValue labeled) {
        if (sheet == null) {
            return 0;
        }
        int column = Columns.index(labeled.labelColumn());
        String wanted = ArabicText.normalizeForMatch(labeled.label());
        for (int row = 1; row <= sheet.lastRow(); row++) {
            String text = sheet.text(row, column);
            if (text != null && ArabicText.normalizeForMatch(text).equals(wanted)) {
                return row;
            }
        }
        return 0;
    }

    private String statementCurrency() {
        String value = dsl.currency();
        if (value == null && dsl.statement().containsKey(StatementField.CURRENCY)) {
            Object read = read(dsl.statement().get(StatementField.CURRENCY), ValueType.CODE, "CURRENCY");
            value = read == null ? null : read.toString().toUpperCase(java.util.Locale.ROOT);
        }
        if (value == null && columns.containsKey(CanonicalField.CURRENCY)) {
            for (int row : dataRows) {
                RawCell cell = sheet.cell(row, columns.get(CanonicalField.CURRENCY));
                if (cell != null) {
                    value = ArabicText.canonicalize(cell.text()).strip().toUpperCase(java.util.Locale.ROOT);
                    break;
                }
            }
        }
        if (value == null) {
            value = context.functionalCurrency();
        }
        if (value == null || !Currencies.isSupported(value)) {
            errors.add(error(0, null, CanonicalField.CURRENCY, "statement_value_missing",
                    "The statement currency is unknown or unsupported: " + value));
            return null;
        }
        return value;
    }

    // --- lines --------------------------------------------------------------------------------------------------------

    private CanonicalLine line(int row, int lineNo) {
        Row r = new Row(row);
        CanonicalLine line = null;
        try {
            line = switch (kind) {
                case REMITTANCE -> remittance(r, lineNo);
                case BANK -> bank(r, lineNo);
                case COURIER_RESPONSE -> response(r, lineNo);
                case OPENING_TB -> tb(r, lineNo);
                case OPENING_ITEMS -> item(r, lineNo);
                default -> R2Lines.line(kind, r, lineNo, currency);
            };
        } catch (IllegalArgumentException | NullPointerException e) {
            if (!r.failed) {
                errors.add(error(row, null, null, "line_invalid", String.valueOf(e.getMessage())));
            }
            return null;
        }
        if (r.failed) {
            return null;
        }
        if (columns.containsKey(CanonicalField.CURRENCY)) {
            String printed = r.text(CanonicalField.CURRENCY);
            if (printed != null && !printed.equalsIgnoreCase(currency)) {
                errors.add(error(row, Columns.letter(columns.get(CanonicalField.CURRENCY)), CanonicalField.CURRENCY,
                        "currency_mismatch", "Line currency " + printed + " differs from the statement's " + currency));
                return null;
            }
        }
        return line;
    }

    private RemittanceLine remittance(Row r, int lineNo) {
        String typeCode = r.code(CanonicalField.LINE_TYPE);
        LineType lineType = typeCode == null ? LineType.PARCEL : LineType.valueOf(typeCode);
        String awb = r.text(CanonicalField.AWB);
        String order = r.text(CanonicalField.ORDER_NUMBER);
        String carrier = r.text(CanonicalField.CARRIER_CODE);
        LocalDate eventDate = r.date(CanonicalField.EVENT_DATE);
        long cod = r.amountOrZero(CanonicalField.COD_AMOUNT);
        Map<FeeType, Long> fees = new EnumMap<>(FeeType.class);
        for (Map.Entry<CanonicalField, FeeType> fee : FEES.entrySet()) {
            Long amount = r.amount(fee.getKey());
            if (amount != null && amount != 0) {
                fees.merge(fee.getValue(), amount, Long::sum);
            }
        }
        long vat = r.amountOrZero(CanonicalField.VAT);
        Long net = r.amount(CanonicalField.NET_AMOUNT);
        Integer grams = r.weightGrams();
        String zone = r.text(CanonicalField.ZONE);
        String description = r.text(CanonicalField.DESCRIPTION);
        if (lineType == LineType.ADJUSTMENT) {
            String adjustment = r.code(CanonicalField.ADJUSTMENT_KIND);
            if (adjustment == null && !r.failed) {
                r.fail(CanonicalField.ADJUSTMENT_KIND, "missing_value", "An ADJUSTMENT line needs ADJUSTMENT_KIND");
            }
            if (r.failed) {
                return null;
            }
            long total = net != null ? net : Math.subtractExact(Math.subtractExact(cod, sum(fees)), vat);
            return new RemittanceLine(lineNo, lineType, awb, order, carrier, eventDate, null, null, null, currency, cod,
                    fees, vat, total, grams, zone, AdjustmentKind.valueOf(adjustment), r.text(CanonicalField.REFERENCE),
                    r.text(CanonicalField.OPEN_ITEM_KEY), description);
        }
        String statusCode = r.code(CanonicalField.STATUS);
        String statusText = r.text(CanonicalField.STATUS);
        RemittanceStatus status = null;
        ReturnReason reason = null;
        if (statusCode != null) {
            ReturnReason implied = TemplateDslRules.RETURNED_WITH_REASON.get(statusCode);
            if (implied != null) {
                status = RemittanceStatus.RETURNED;
                reason = implied;
            } else {
                status = RemittanceStatus.valueOf(statusCode);
            }
        }
        String reasonCode = r.code(CanonicalField.RETURN_REASON);
        if (reasonCode != null) {
            reason = ReturnReason.valueOf(reasonCode);
            if (status != RemittanceStatus.RETURNED) {
                r.fail(CanonicalField.RETURN_REASON, "return_reason_without_return",
                        "Return reason " + reasonCode + " on a line with status " + status);
            }
        }
        if (r.failed) {
            return null;
        }
        long total = net != null ? net : Math.subtractExact(Math.subtractExact(cod, sum(fees)), vat);
        return new RemittanceLine(lineNo, LineType.PARCEL, awb, order, carrier, eventDate, status, reason, statusText,
                currency, cod, fees, vat, total, grams, zone, null, null, null, description);
    }

    private BankLine bank(Row r, int lineNo) {
        LocalDate booking = r.date(CanonicalField.BOOKING_DATE);
        LocalDate value = r.date(CanonicalField.VALUE_DATE);
        long amount;
        if (columns.containsKey(CanonicalField.AMOUNT) || dsl.defaults().containsKey(CanonicalField.AMOUNT)) {
            Long read = r.amount(CanonicalField.AMOUNT);
            amount = read == null ? 0 : read;
            if (read == null && !r.failed) {
                r.fail(CanonicalField.AMOUNT, "missing_value", "The amount is blank");
            }
        } else {
            amount = Math.subtractExact(r.amountOrZero(CanonicalField.CREDIT), r.amountOrZero(CanonicalField.DEBIT));
        }
        if (!r.failed && amount == 0) {
            r.fail(CanonicalField.AMOUNT, "zero_amount", "A bank line of 0 (no debit and no credit)");
        }
        Long balanceAfter = r.amount(CanonicalField.BALANCE_AFTER);
        if (r.failed) {
            return null;
        }
        return new BankLine(lineNo, booking != null ? booking : value, value != null ? value : booking, currency, amount,
                r.text(CanonicalField.DESCRIPTION), r.text(CanonicalField.REFERENCE),
                r.text(CanonicalField.BANK_REFERENCE), r.text(CanonicalField.TRANSACTION_CODE), balanceAfter);
    }

    private CourierResponseLine response(Row r, int lineNo) {
        String decision = r.code(CanonicalField.DECISION);
        Long accepted = r.amount(CanonicalField.ACCEPTED_AMOUNT);
        Long claimed = r.amount(CanonicalField.CLAIMED_AMOUNT);
        if (accepted == null && !r.failed) {
            r.fail(CanonicalField.ACCEPTED_AMOUNT, "missing_value", "The accepted amount is blank");
        }
        if (r.failed) {
            return null;
        }
        return new CourierResponseLine(lineNo, r.text(CanonicalField.TICKET), r.text(CanonicalField.CLAIM_NUMBER),
                r.text(CanonicalField.AWB), decision == null ? null : ResponseDecision.valueOf(decision),
                r.text(CanonicalField.REASON_CODE), currency, claimed == null ? accepted : claimed, accepted,
                r.date(CanonicalField.RESPONSE_DATE), r.text(CanonicalField.DESCRIPTION));
    }

    private OpeningTbLine tb(Row r, int lineNo) {
        long debit = r.amountOrZero(CanonicalField.DEBIT);
        long credit = r.amountOrZero(CanonicalField.CREDIT);
        String account = r.text(CanonicalField.ACCOUNT_CODE);
        if (r.failed) {
            return null;
        }
        return new OpeningTbLine(lineNo, account, r.text(CanonicalField.ACCOUNT_NAME), currency, debit, credit);
    }

    private OpeningItemLine item(Row r, int lineNo) {
        String type = r.code(CanonicalField.ITEM_TYPE);
        Long amount = r.amount(CanonicalField.AMOUNT);
        if (type == null && !r.failed) {
            r.fail(CanonicalField.ITEM_TYPE, "missing_value", "The item type is blank");
        }
        if (amount == null && !r.failed) {
            r.fail(CanonicalField.AMOUNT, "missing_value", "The amount is blank");
        }
        LocalDate periodStart = r.date(CanonicalField.ITEM_PERIOD_START);
        LocalDate periodEnd = r.date(CanonicalField.ITEM_PERIOD_END);
        LocalDate itemDate = r.date(CanonicalField.ITEM_DATE);
        if (r.failed) {
            return null;
        }
        return new OpeningItemLine(lineNo, OpenItemType.valueOf(type), r.text(CanonicalField.ACCOUNT_CODE),
                r.text(CanonicalField.PROVIDER_CODE), r.text(CanonicalField.AWB), r.text(CanonicalField.ORDER_NUMBER),
                r.text(CanonicalField.ITEM_STATEMENT_REF), periodStart, periodEnd,
                r.text(CanonicalField.MONEY_ACCOUNT_CODE), r.text(CanonicalField.BANK_NAME), itemDate, currency, amount,
                r.text(CanonicalField.OPEN_ITEM_KEY));
    }

    private static long sum(Map<FeeType, Long> fees) {
        long total = 0;
        for (long fee : fees.values()) {
            total = Math.addExact(total, fee);
        }
        return total;
    }

    /** One data row: reads its fields, records row errors once per cell. */
    final class Row implements R2Lines.Cells {

        final int row;
        boolean failed;

        Row(int row) {
            this.row = row;
        }

        public void fail(CanonicalField field, String code, String message) {
            failed = true;
            Integer column = columns.get(field);
            errors.add(error(row, column == null ? null : Columns.letter(column), field, code, message));
        }

        /** The cell of a bound field, or null (unbound or blank). */
        RawCell cell(CanonicalField field) {
            Integer column = columns.get(field);
            return column == null ? null : sheet.cell(row, column);
        }

        /** Canonical text of the field (cell, else default), null when blank. */
        public String text(CanonicalField field) {
            RawCell cell = cell(field);
            String value = cell == null ? dsl.defaults().get(field) : cell.text();
            return canonical(value);
        }

        public String code(CanonicalField field) {
            String printed = text(field);
            if (printed == null) {
                return null;
            }
            String code = mapCode(field, printed);
            if (code == null) {
                fail(field, "unmapped_value", "'" + printed + "' is not a known " + field + " value");
            }
            return code;
        }

        public LocalDate date(CanonicalField field) {
            RawCell cell = cell(field);
            if (cell == null) {
                String fallback = dsl.defaults().get(field);
                if (fallback == null) {
                    return null;
                }
                LocalDate date = DateReader.read(fallback, dsl.dates());
                if (date == null) {
                    fail(field, DateReader.UNPARSEABLE, "Default '" + fallback + "' is not a date");
                }
                return date;
            }
            LocalDate date = DateReader.read(cell, dsl.dates(), book.date1904());
            if (date == null) {
                fail(field, DateReader.UNPARSEABLE, "'" + cell.text() + "' is not a " + dsl.dates() + " date");
            }
            return date;
        }

        public Long amount(CanonicalField field) {
            RawCell cell = cell(field);
            try {
                if (cell == null) {
                    String fallback = dsl.defaults().get(field);
                    return fallback == null ? null
                            : NumberReader.toMinor(NumberReader.read(fallback, dsl.numbers()), scale, false);
                }
                BigDecimal value = NumberReader.read(cell, dsl.numbers());
                return NumberReader.toMinor(value, scale, cell.kind() != RawCell.Kind.TEXT);
            } catch (NumberReader.NumberProblem e) {
                fail(field, e.code(), e.getMessage());
                return null;
            }
        }

        public long amountOrZero(CanonicalField field) {
            Long value = amount(field);
            return value == null ? 0 : value;
        }

        @Override
        public Long integer(CanonicalField field) {
            RawCell cell = cell(field);
            String fallback = dsl.defaults().get(field);
            if (cell == null && fallback == null) {
                return null;
            }
            try {
                BigDecimal value = cell != null ? NumberReader.read(cell, dsl.numbers())
                        : NumberReader.read(fallback, dsl.numbers());
                return value.longValueExact();
            } catch (NumberReader.NumberProblem e) {
                fail(field, e.code(), e.getMessage());
                return null;
            } catch (ArithmeticException e) {
                fail(field, NumberReader.UNPARSEABLE, "Not a whole number");
                return null;
            }
        }

        @Override
        public boolean failed() {
            return failed;
        }

        Integer weightGrams() {
            RawCell cell = cell(CanonicalField.WEIGHT);
            String fallback = dsl.defaults().get(CanonicalField.WEIGHT);
            if (cell == null && fallback == null) {
                return null;
            }
            try {
                BigDecimal value = cell != null ? NumberReader.read(cell, dsl.numbers())
                        : NumberReader.read(fallback, dsl.numbers());
                BigDecimal grams = dsl.weightUnit() == WeightUnit.GRAMS ? value : value.movePointRight(3);
                return grams.setScale(0, RoundingMode.HALF_UP).intValueExact();
            } catch (NumberReader.NumberProblem e) {
                fail(CanonicalField.WEIGHT, e.code(), e.getMessage());
                return null;
            } catch (ArithmeticException e) {
                fail(CanonicalField.WEIGHT, NumberReader.UNPARSEABLE, "The weight is out of range");
                return null;
            }
        }
    }

    /** The code a printed value maps to (value map, else the vocabulary's own name), or null when unmapped. */
    String mapCode(CanonicalField field, String printed) {
        Map<String, String> map = dsl.valueMaps().get(field);
        String normalized = ArabicText.normalizeForMatch(printed);
        if (map != null) {
            for (Map.Entry<String, String> entry : map.entrySet()) {
                if (ArabicText.normalizeForMatch(entry.getKey()).equals(normalized)) {
                    return entry.getValue();
                }
            }
        }
        Set<String> vocabulary = vocabulary(field);
        if (vocabulary == null) {
            return printed;
        }
        String asName = printed.strip().toUpperCase(java.util.Locale.ROOT).replace(' ', '_').replace('-', '_');
        return vocabulary.contains(asName) ? asName : null;
    }

    private Set<String> vocabulary(CanonicalField field) {
        return switch (field) {
            case STATUS -> {
                Set<String> all = names(RemittanceStatus.values());
                all.addAll(TemplateDslRules.RETURNED_WITH_REASON.keySet());
                yield all;
            }
            case RETURN_REASON -> names(ReturnReason.values());
            case ADJUSTMENT_KIND -> names(AdjustmentKind.values());
            case LINE_TYPE -> {
                Set<String> types = new HashSet<>();
                kind.lineTypes().forEach(t -> types.add(t.name()));
                yield types;
            }
            case DECISION -> names(ResponseDecision.values());
            case ITEM_TYPE -> names(OpenItemType.values());
            default -> null;
        };
    }

    private static Set<String> names(Enum<?>[] values) {
        Set<String> names = new HashSet<>();
        for (Enum<?> value : values) {
            names.add(value.name());
        }
        return names;
    }

    // --- statement values and totals ----------------------------------------------------------------------------------

    private StatementValues statementValues(List<ParsedLine> lines) {
        Map<StatementField, Object> read = new EnumMap<>(StatementField.class);
        for (Map.Entry<StatementField, ValueSource> entry : dsl.statement().entrySet()) {
            if (entry.getKey() == StatementField.CURRENCY) {
                continue;
            }
            ValueType type = entry.getKey().type();
            Object value = read(entry.getValue(), type, entry.getKey().name());
            if (value != null) {
                read.put(entry.getKey(), value);
            }
        }
        LocalDate minDate = null;
        LocalDate maxDate = null;
        for (ParsedLine line : lines) {
            LocalDate date = line.line().txnDate();
            if (date != null) {
                minDate = minDate == null || date.isBefore(minDate) ? date : minDate;
                maxDate = maxDate == null || date.isAfter(maxDate) ? date : maxDate;
            }
        }
        LocalDate start = (LocalDate) read.getOrDefault(StatementField.PERIOD_START, minDate);
        LocalDate end = (LocalDate) read.getOrDefault(StatementField.PERIOD_END, maxDate);
        LocalDate date = (LocalDate) read.getOrDefault(StatementField.STATEMENT_DATE, end);
        String account = (String) read.get(StatementField.ACCOUNT_REF);
        String ref = (String) read.get(StatementField.STATEMENT_REF);
        if (ref == null && (kind == StatementKind.BANK || kind == StatementKind.CARD) && account != null && start != null && end != null) {
            ref = account + ":" + start + ".." + end;
        }
        if (ref == null && kind != StatementKind.CASH_COUNT && !dsl.statement().containsKey(StatementField.STATEMENT_REF)) {
            errors.add(error(0, null, null, "statement_value_missing", "The statement ref is missing"));
        }
        if ((start == null || end == null) && !lines.isEmpty() && !dsl.statement().containsKey(StatementField.PERIOD_START)) {
            errors.add(error(0, null, null, "statement_value_missing", "The statement period is unknown"));
        }
        Long opening = (Long) read.get(StatementField.OPENING_BALANCE);
        Long closing = (Long) read.get(StatementField.CLOSING_BALANCE);
        String counterparty = (String) read.get(StatementField.COUNTERPARTY_CODE);
        return new StatementValues(ref, date, start, end, account, currency, opening, closing, counterparty);
    }

    private Map<DeclaredTotal, Long> declaredTotals() {
        Map<DeclaredTotal, Long> declared = new LinkedHashMap<>();
        for (Map.Entry<DeclaredTotal, ValueSource> entry : dsl.totals().entrySet()) {
            Object value = read(entry.getValue(), entry.getKey().type(), entry.getKey().name());
            if (value instanceof Long amount) {
                declared.put(entry.getKey(), amount);
            }
        }
        return declared;
    }

    /** Reads a value source as {@code type}; records {@code statement_value_missing} and answers null on failure. */
    private Object read(ValueSource source, ValueType type, String name) {
        Located located = locate(source, name);
        if (located == null) {
            return null;
        }
        if (located.cell == null && located.text == null) {
            errors.add(error(located.row, located.column, null, "statement_value_missing", name + " is blank"));
            return null;
        }
        Object value = typed(located, type, source instanceof ValueSource.DateRangeCell range ? range.part() : null);
        if (value == null) {
            errors.add(error(located.row, located.column, null, "statement_value_missing",
                    name + ": '" + (located.cell != null ? located.cell.text() : located.text) + "' is not a valid "
                            + type.name().toLowerCase(java.util.Locale.ROOT)));
        }
        return value;
    }

    private record Located(RawCell cell, String text, int row, String column, boolean fromNumericCell) {
    }

    private Located locate(ValueSource source, String name) {
        return switch (source) {
            case ValueSource.Cell cell -> {
                RawSheet target = sheetNamed(cell.sheet());
                if (target == null) {
                    errors.add(error(0, null, null, "statement_value_missing", name + ": no sheet '" + cell.sheet() + "'"));
                    yield null;
                }
                Columns.CellRef ref = Columns.CellRef.parse(cell.cell());
                yield new Located(target.cell(ref.row(), ref.column()), null, ref.row(), Columns.letter(ref.column()), false);
            }
            case ValueSource.DateRangeCell range -> {
                RawSheet target = sheetNamed(range.sheet());
                if (target == null) {
                    errors.add(error(0, null, null, "statement_value_missing", name + ": no sheet '" + range.sheet() + "'"));
                    yield null;
                }
                Columns.CellRef ref = Columns.CellRef.parse(range.cell());
                yield new Located(target.cell(ref.row(), ref.column()), null, ref.row(), Columns.letter(ref.column()), false);
            }
            case ValueSource.LabeledValue labeled -> {
                RawSheet target = sheetNamed(labeled.sheet());
                int row = labeledRow(target, labeled);
                if (row == 0) {
                    errors.add(error(0, labeled.labelColumn(), null, "statement_value_missing",
                            name + ": no row labelled '" + labeled.label() + "' in column " + labeled.labelColumn()));
                    yield null;
                }
                int column = Columns.index(labeled.valueColumn());
                yield new Located(target.cell(row, column), null, row, labeled.valueColumn(), false);
            }
            case ValueSource.DataColumn data -> dataColumn(data, name);
            case ValueSource.FileName file -> new Located(null, fileNamePart(file.part()), 0, null, false);
            case ValueSource.Constant constant -> new Located(null, constant.value(), 0, null, false);
            case ValueSource.EntityOpeningDate opening -> {
                if (context.openingPeriodEnd() == null) {
                    errors.add(error(0, null, null, "entity_opening_date_missing",
                            "The entity has no opening period end (go-live setup)"));
                    yield null;
                }
                yield new Located(null, context.openingPeriodEnd().toString(), 0, null, false);
            }
        };
    }

    private Located dataColumn(ValueSource.DataColumn data, String name) {
        Integer column = null;
        if (data.field() != null) {
            column = columns.get(data.field());
        } else if (data.column() != null) {
            column = Columns.index(data.column());
        } else {
            List<String> wanted = data.header().stream().map(ArabicText::normalizeForMatch).toList();
            for (int c = 0; c < sheet.columnCount() && column == null; c++) {
                List<String> path = LayoutFingerprint.headerPath(sheet, dsl.header().firstRow(), dsl.header().rowCount(), c)
                        .stream().map(ArabicText::normalizeForMatch).toList();
                if (path.equals(wanted)) {
                    column = c;
                }
            }
        }
        if (column == null) {
            errors.add(error(dsl.header().lastRow(), null, data.field(), "statement_value_missing",
                    name + ": the data column " + (data.header() != null ? data.header() : data.field()) + " is missing"));
            return null;
        }
        List<Located> values = new ArrayList<>();
        for (int row : dataRows) {
            RawCell cell = sheet.cell(row, column);
            if (cell != null) {
                values.add(new Located(cell, null, row, Columns.letter(column), false));
            }
        }
        if (values.isEmpty()) {
            return new Located(null, null, 0, Columns.letter(column), false);
        }
        return switch (data.pick()) {
            case FIRST -> values.getFirst();
            case LAST -> values.getLast();
            case MIN, MAX -> {
                Located best = null;
                Comparable<Object> bestKey = null;
                for (Located candidate : values) {
                    @SuppressWarnings("unchecked")
                    Comparable<Object> key = (Comparable<Object>) comparable(candidate);
                    if (key == null) {
                        continue;
                    }
                    int cmp = bestKey == null ? 0 : key.compareTo(bestKey);
                    if (best == null || (data.pick() == ValueSource.Pick.MIN ? cmp < 0 : cmp > 0)) {
                        best = candidate;
                        bestKey = key;
                    }
                }
                yield best != null ? best : values.getFirst();
            }
        };
    }

    private Object comparable(Located located) {
        LocalDate date = DateReader.read(located.cell, dsl.dates(), book.date1904());
        if (date != null) {
            return date;
        }
        try {
            return NumberReader.read(located.cell, dsl.numbers());
        } catch (NumberReader.NumberProblem e) {
            return null;
        }
    }

    private Object typed(Located located, ValueType type, ValueSource.RangePart part) {
        RawCell cell = located.cell;
        String text = cell != null ? cell.text() : located.text;
        switch (type) {
            case TEXT, CODE -> {
                return canonical(text);
            }
            case DATE -> {
                if (part != null) {
                    List<LocalDate> dates = DateReader.readAll(text, dsl.dates() == null
                            ? app.mizan.intake.internal.template.DateFormat.YMD : dsl.dates());
                    int index = part == ValueSource.RangePart.FIRST ? 0 : 1;
                    return dates.size() > index ? dates.get(index) : null;
                }
                if (cell != null) {
                    return DateReader.read(cell, dsl.dates(), book.date1904());
                }
                LocalDate date = DateReader.read(text, app.mizan.intake.internal.template.DateFormat.YMD);
                return date != null ? date : DateReader.read(text, dsl.dates());
            }
            case AMOUNT -> {
                try {
                    BigDecimal value = cell != null ? NumberReader.read(cell, dsl.numbers())
                            : NumberReader.read(text, dsl.numbers());
                    return NumberReader.toMinor(value, scale, cell != null && cell.kind() != RawCell.Kind.TEXT);
                } catch (NumberReader.NumberProblem e) {
                    return null;
                }
            }
            case INTEGER, DECIMAL -> {
                try {
                    TemplateDsl.NumberFormat lenient = new TemplateDsl.NumberFormat(
                            TemplateDsl.NumberFormat.DigitSet.AUTO, dsl.numbers().decimalSeparator(),
                            dsl.numbers().thousandsSeparator(), dsl.numbers().sign());
                    BigDecimal value = cell != null ? NumberReader.read(cell, lenient) : NumberReader.read(text, lenient);
                    return value.stripTrailingZeros().scale() > 0 ? null : value.longValueExact();
                } catch (NumberReader.NumberProblem | ArithmeticException e) {
                    return null;
                }
            }
        }
        return null;
    }

    private String fileNamePart(ValueSource.FileNamePart part) {
        String name = context.fileName() == null ? "" : context.fileName();
        int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        String base = name.substring(slash + 1);
        int dot = base.lastIndexOf('.');
        String stem = dot > 0 ? base.substring(0, dot) : base;
        return switch (part) {
            case STEM -> stem.isBlank() ? null : stem;
            case MONTH_START, MONTH_END -> {
                Matcher m = YEAR_MONTH.matcher(stem);
                if (!m.find()) {
                    yield null;
                }
                YearMonth month;
                try {
                    month = YearMonth.of(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)));
                } catch (java.time.DateTimeException e) {
                    yield null;
                }
                yield (part == ValueSource.FileNamePart.MONTH_START ? month.atDay(1) : month.atEndOfMonth()).toString();
            }
            case DATE -> {
                Matcher m = ISO_DATE.matcher(stem);
                yield m.find() ? m.group(1) : null;
            }
        };
    }

    // --- helpers ------------------------------------------------------------------------------------------------------

    static String canonical(String text) {
        if (text == null) {
            return null;
        }
        String canonical = ArabicText.canonicalize(text).strip();
        return canonical.isEmpty() ? null : canonical;
    }

    private static StatementValues empty() {
        return new StatementValues(null, null, null, null, null, null, null, null, null);
    }

    private ParseResult result(List<ParsedLine> lines, StatementValues values, Map<DeclaredTotal, Long> declared) {
        return new ParseResult(lines, values, declared, errors, warnings);
    }

    private static RowErrorView error(int row, String column, CanonicalField field, String code, String message) {
        return new RowErrorView(row, column, field, code, message);
    }
}
