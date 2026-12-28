package app.mizan.intake.ai;

import app.mizan.intake.StatementKind;
import app.mizan.intake.ai.TemplateDraft.ColumnBinding;
import app.mizan.intake.ai.TemplateDraft.ConstantKind;
import app.mizan.intake.ai.TemplateDraft.ConstantSource;
import app.mizan.intake.ai.TemplateDraft.TargetField;
import app.mizan.intake.ai.TemplateDraft.TotalCell;
import app.mizan.intake.ai.TemplateDraft.TotalField;
import app.mizan.intake.ai.TemplateDraft.TotalsKind;
import app.mizan.intake.ai.TemplateDraft.TotalsLocator;
import app.mizan.intake.internal.parse.GoldenFiles;
import app.mizan.intake.internal.parse.Oracle;
import app.mizan.intake.internal.parse.ParseResult;
import app.mizan.intake.internal.parse.PreviewFacts;
import app.mizan.intake.internal.parse.TemplateParser;
import app.mizan.intake.internal.read.Columns;
import app.mizan.intake.internal.read.RawBook;
import app.mizan.intake.internal.read.RawFiles;
import app.mizan.intake.internal.template.DateFormat;
import app.mizan.intake.internal.template.TemplateDsl;
import app.mizan.intake.internal.template.TemplateDsl.NumberFormat.DecimalSeparator;
import app.mizan.intake.internal.template.TemplateDsl.NumberFormat.DigitSet;
import app.mizan.intake.internal.template.TemplateDsl.NumberFormat.SignConvention;
import app.mizan.intake.internal.template.TemplateDsl.NumberFormat.ThousandsSeparator;
import app.mizan.seed.generator.LayoutPack;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The hand-written answers of the DEV split (r3.md 4.8, 6.1): the source of the authored fixtures and the few-shot
 * examples. No model produced them. There is, by rule, no answer here for a held-out layout.
 */
final class DevDrafts {

    static final String HERO = "L01";

    /** A dev layout with its masked copy. */
    record Case(LayoutPack.Layout layout, MaskedFile masked) {
    }

    private static List<LayoutPack.Layout> layouts;

    private DevDrafts() {
    }

    static synchronized List<LayoutPack.Layout> layouts() {
        if (layouts == null) {
            layouts = LayoutPack.layouts();
        }
        return layouts;
    }

    static Case dev(String id) {
        LayoutPack.Layout layout = layouts().stream().filter(l -> l.id().equals(id)).findFirst().orElseThrow();
        if (!layout.split().equals(LayoutPack.DEV)) {
            throw new IllegalArgumentException(id + " is held out");
        }
        return new Case(layout, mask(layout));
    }

    static MaskedFile mask(LayoutPack.Layout layout) {
        return MaskedFile.of(RawFiles.read(layout.bytes()), layout.fileName());
    }

    /** The authored answers, one per turn. */
    static List<TemplateDraft> answers(Case c) {
        return switch (c.layout().id()) {
            case "L01" -> List.of(hero(c, SignConvention.SIGNED), hero(c, SignConvention.PARENTHESES));
            case "L02" -> List.of(european(c));
            case "L03" -> List.of(extended(c));
            case "L04" -> List.of(contradiction(c), contradiction(c));
            default -> throw new IllegalArgumentException(c.layout().id());
        };
    }

    static TemplateDraft hero(Case c, SignConvention sign) {
        String sheet = "تفاصيل الشحنات";
        String summary = "ملخص";
        Map<TargetField, List<String>> headers = new LinkedHashMap<>();
        headers.put(TargetField.AWB, List.of("بيانات الشحنة", "رقم البوليصة"));
        headers.put(TargetField.ORDER_NUMBER, List.of("بيانات الشحنة", "رقم الطلب"));
        headers.put(TargetField.EVENT_DATE, List.of("بيانات الشحنة", "تاريخ التسليم"));
        headers.put(TargetField.STATUS, List.of("بيانات الشحنة", "الحالة"));
        headers.put(TargetField.COD_AMOUNT, List.of("مبلغ التحصيل"));
        headers.put(TargetField.DELIVERY_FEE, List.of("الرسوم", "الشحن"));
        headers.put(TargetField.COD_FEE, List.of("الرسوم", "التحصيل"));
        headers.put(TargetField.RETURN_FEE, List.of("الرسوم", "المرتجع"));
        headers.put(TargetField.REFUSAL_FEE, List.of("الرسوم", "رفض الاستلام"));
        headers.put(TargetField.VAT, List.of("الإجمالي", "الضريبة"));
        headers.put(TargetField.NET_AMOUNT, List.of("الإجمالي", "الصافي"));
        return new TemplateDraft(sheet, 1, 2, 3, bindings(c, sheet, 1, 2, 3, headers), DateFormat.DMY,
                DigitSet.ARABIC_INDIC, DecimalSeparator.ARABIC, ThousandsSeparator.ARABIC, sign, List.of(),
                new TotalsLocator(TotalsKind.SUMMARY_SHEET, summary, List.of(
                        total(c, summary, TotalField.LINE_COUNT, "B4", "A4"),
                        total(c, summary, TotalField.COD_TOTAL, "B5", "A5"),
                        total(c, summary, TotalField.FEES_TOTAL, "B6", "A6"),
                        total(c, summary, TotalField.VAT_TOTAL, "B7", "A7"),
                        total(c, summary, TotalField.NET_TOTAL, "B8", "A8"))),
                constant(c, summary, "B1"), constant(c, summary, "B2"), constant(c, summary, "B3"));
    }

    /** L02: CSV, English, 1.234,56, trailing minus, footer totals. */
    static TemplateDraft european(Case c) {
        int footer = c.masked().sheet("").raw().lastRow();
        return new TemplateDraft("", 4, 4, 5, bindings(c, "", 4, 4, 5, english()), DateFormat.DMY, DigitSet.LATIN,
                DecimalSeparator.COMMA, ThousandsSeparator.DOT, SignConvention.TRAILING_MINUS, List.of(),
                footer(c, "", footer), constant(c, "", "B1"), constant(c, "", "B2"), constant(c, "", "B3"));
    }

    /** L03: Arabic, two header rows under a block of totals, extended digits, columns with personal data. */
    static TemplateDraft extended(Case c) {
        String sheet = "بيان التوريد";
        Map<TargetField, List<String>> headers = new LinkedHashMap<>();
        headers.put(TargetField.AWB, List.of("الشحنة", "كود الشحنة"));
        headers.put(TargetField.ORDER_NUMBER, List.of("الشحنة", "مرجع التاجر"));
        headers.put(TargetField.EVENT_DATE, List.of("الشحنة", "تاريخ الحركة"));
        headers.put(TargetField.STATUS, List.of("الشحنة", "النتيجة"));
        headers.put(TargetField.DELIVERY_FEE, List.of("رسوم الخدمة", "توصيل"));
        headers.put(TargetField.COD_FEE, List.of("رسوم الخدمة", "عمولة تحصيل"));
        headers.put(TargetField.RETURN_FEE, List.of("رسوم الخدمة", "إرجاع"));
        headers.put(TargetField.REFUSAL_FEE, List.of("رسوم الخدمة", "رفض"));
        headers.put(TargetField.COD_AMOUNT, List.of("المستحقات", "المبلغ المحصل"));
        headers.put(TargetField.VAT, List.of("المستحقات", "ض.ق.م"));
        headers.put(TargetField.NET_AMOUNT, List.of("المستحقات", "صافي التاجر"));
        return new TemplateDraft(sheet, 10, 11, 12, bindings(c, sheet, 10, 11, 12, headers), DateFormat.YMD,
                DigitSet.ARABIC_INDIC, DecimalSeparator.ARABIC, ThousandsSeparator.ARABIC, SignConvention.SIGNED,
                List.of(), new TotalsLocator(TotalsKind.SUMMARY_SHEET, sheet, List.of(
                        total(c, sheet, TotalField.LINE_COUNT, "B4", "A4"),
                        total(c, sheet, TotalField.COD_TOTAL, "B5", "A5"),
                        total(c, sheet, TotalField.FEES_TOTAL, "B6", "A6"),
                        total(c, sheet, TotalField.VAT_TOTAL, "B7", "A7"),
                        total(c, sheet, TotalField.NET_TOTAL, "B8", "A8"))),
                constant(c, sheet, "B1"), constant(c, sheet, "B2"), constant(c, sheet, "B3"));
    }

    /** L04: a correct reading of a file whose own totals contradict its lines; the oracle must refuse it. */
    static TemplateDraft contradiction(Case c) {
        String sheet = "Settlement";
        int footer = c.masked().sheet(sheet).raw().lastRow();
        return new TemplateDraft(sheet, 5, 5, 6, bindings(c, sheet, 5, 5, 6, english()), DateFormat.YMD,
                DigitSet.AUTO, DecimalSeparator.DOT, ThousandsSeparator.COMMA, SignConvention.SIGNED, List.of(),
                footer(c, sheet, footer), constant(c, sheet, "B1"), constant(c, sheet, "B2"),
                constant(c, sheet, "B3"));
    }

    private static Map<TargetField, List<String>> english() {
        Map<TargetField, List<String>> headers = new LinkedHashMap<>();
        headers.put(TargetField.AWB, List.of("Tracking ID"));
        headers.put(TargetField.ORDER_NUMBER, List.of("Merchant Ref"));
        headers.put(TargetField.EVENT_DATE, List.of("Closed On"));
        headers.put(TargetField.STATUS, List.of("Outcome"));
        headers.put(TargetField.DELIVERY_FEE, List.of("Shipping"));
        headers.put(TargetField.COD_FEE, List.of("Cash Handling"));
        headers.put(TargetField.RETURN_FEE, List.of("RTO"));
        headers.put(TargetField.REFUSAL_FEE, List.of("Refused"));
        headers.put(TargetField.COD_AMOUNT, List.of("Cash Collected"));
        headers.put(TargetField.VAT, List.of("Tax"));
        headers.put(TargetField.NET_AMOUNT, List.of("Merchant Payout"));
        return headers;
    }

    private static TotalsLocator footer(Case c, String sheet, int row) {
        return new TotalsLocator(TotalsKind.FOOTER_ROW, sheet, List.of(
                total(c, sheet, TotalField.LINE_COUNT, "B" + row, "A" + row),
                total(c, sheet, TotalField.DELIVERY_FEE_TOTAL, "E" + row, "A" + row),
                total(c, sheet, TotalField.COD_FEE_TOTAL, "F" + row, "A" + row),
                total(c, sheet, TotalField.RETURN_FEE_TOTAL, "G" + row, "A" + row),
                total(c, sheet, TotalField.REFUSAL_FEE_TOTAL, "H" + row, "A" + row),
                total(c, sheet, TotalField.COD_TOTAL, "I" + row, "A" + row),
                total(c, sheet, TotalField.VAT_TOTAL, "J" + row, "A" + row),
                total(c, sheet, TotalField.NET_TOTAL, "K" + row, "A" + row)));
    }

    /** Finds each column by its last header text and quotes its first filled data cell. */
    private static List<ColumnBinding> bindings(Case c, String sheet, int first, int last, int data,
            Map<TargetField, List<String>> headers) {
        MaskedFile.Sheet s = c.masked().sheet(sheet);
        List<ColumnBinding> bindings = new ArrayList<>();
        headers.forEach((field, path) -> {
            for (int row = last; row >= first; row--) {
                for (var cell : s.rows().get(row).entrySet()) {
                    boolean child = path.size() == 1 || row == last;
                    if (child && MaskedFile.canonical(cell.getValue().text())
                            .equals(MaskedFile.canonical(path.getLast()))) {
                        int sample = s.rows().tailMap(data).keySet().stream()
                                .filter(r -> s.cell(r, cell.getKey()) != null).findFirst().orElseThrow();
                        bindings.add(new ColumnBinding(field, path, Columns.letter(cell.getKey()) + sample,
                                s.cell(sample, cell.getKey()).text()));
                        return;
                    }
                }
            }
            throw new IllegalStateException("No column " + path);
        });
        return bindings;
    }

    private static String quote(Case c, String sheet, String cell) {
        Columns.CellRef ref = Columns.CellRef.parse(cell);
        return c.masked().sheet(sheet).cell(ref.row(), ref.column()).text();
    }

    private static TotalCell total(Case c, String sheet, TotalField field, String cell, String label) {
        quote(c, sheet, cell);
        return new TotalCell(field, cell, quote(c, sheet, label));
    }

    private static ConstantSource constant(Case c, String sheet, String cell) {
        return new ConstantSource(ConstantKind.CELL, sheet, cell, quote(c, sheet, cell));
    }

    // --- the real file, in memory ----------------------------------------------------------------------------------

    static ParseResult parse(LayoutPack.Layout layout, StatementKind kind, TemplateDsl dsl) {
        RawBook book = RawFiles.read(layout.bytes(), dsl.format(), dsl.csv());
        return TemplateParser.parse(dsl, kind, book, GoldenFiles.context(layout.fileName()));
    }

    /** A8 without a database: no bank credits, so tier 2 never decides. */
    static TemplateDraftEngine.OracleVerdict oracle(LayoutPack.Layout layout, StatementKind kind, TemplateDsl dsl) {
        ParseResult parse = parse(layout, kind, dsl);
        if (parse.hasErrors() || parse.lines().isEmpty()) {
            return new TemplateDraftEngine.OracleVerdict(false, null, parse.errors().size() + " rows do not read",
                    Map.of("rowErrors", parse.errors().size()));
        }
        return TemplateDraftService.oracleVerdict(Oracle.evaluate(kind, dsl, parse, Oracle.BankCredits.NONE,
                (date, days) -> date.plusDays(days)), parse.values().statementRef() != null);
    }

    static String canonicalSha(LayoutPack.Layout layout, StatementKind kind, TemplateDsl dsl) {
        ParseResult parse = parse(layout, kind, dsl);
        return PreviewFacts.canonicalLinesSha256(parse.values().statementRef(), parse.canonicalLines());
    }
}
