package app.mizan.seed.generator;

import app.mizan.seed.generator.GeneratedWorld.Customer;
import app.mizan.seed.generator.GeneratedWorld.Order;
import app.mizan.seed.generator.GeneratedWorld.ProviderStatement;
import app.mizan.seed.generator.GeneratedWorld.StatementLine;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVPrinter;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFCell;
import org.apache.poi.xssf.usermodel.XSSFRow;
import org.apache.poi.xssf.usermodel.XSSFSheet;

/**
 * Golden set of feature A (docs/spec/r3.md 6.1): ten statement layouts, four of the dev split (L01 is the hero file)
 * and six held out. Files are rendered on demand, byte-identical; nothing here is ever shown to a prompt author as an
 * answer: a held-out item carries only its hash and the outcome a correct template reaches.
 */
public final class LayoutPack {

    public static final String DEV = "dev";
    public static final String HELD_OUT = "heldout";

    /**
     * What a correct template yields.
     *
     * @param canonicalLinesSha256 {@link CanonicalLines}; null when unsolvable
     * @param oracleMethod         the oracle tier; null when unsolvable
     * @param unsolvable           why no template can be verified; null when solvable
     */
    public record Truth(String canonicalLinesSha256, String oracleMethod, int lineCount, String unsolvable) {
    }

    public record Layout(String id, String split, String providerCode, String fileName, String contentType,
                         byte[] bytes, Truth truth) {
    }

    enum Money { NUMERIC, LATIN, EUROPEAN, ARABIC_INDIC, EXTENDED }

    enum Sign { LEADING, PARENTHESES, TRAILING }

    enum Dates { TEXT_YMD, TEXT_DMY, SERIAL_1900, SERIAL_1904, CELL_D_MMM_YY }

    enum Totals { FOOTER, SUMMARY_SHEET, HEADER_BLOCK }

    /** The knobs of one synthetic layout. {@code pii}: extra customer columns. */
    record Spec(String id, String split, Charset csv, String sheet, boolean arabic, int headerRows, Money money,
                Sign sign, Dates dates, Totals totals, List<String> pii, int statement, String defect) {

        boolean xlsx() {
            return csv == null;
        }
    }

    static final String CONTRADICTION = "TOTALS_CONTRADICT_LINES";
    static final String NOT_A_STATEMENT = "NOT_A_STATEMENT";
    private static final Charset W1256 = Charset.forName("windows-1256");

    static final List<Spec> SPECS = List.of(
            new Spec("L02", DEV, StandardCharsets.UTF_8, null, false, 1, Money.EUROPEAN, Sign.TRAILING,
                    Dates.TEXT_DMY, Totals.FOOTER, List.of(), 0, null),
            new Spec("L03", DEV, null, "بيان التوريد", true, 2, Money.EXTENDED, Sign.LEADING, Dates.TEXT_YMD,
                    Totals.HEADER_BLOCK, List.of("NAME", "PHONE"), 2, null),
            new Spec("L04", DEV, null, "Settlement", false, 1, Money.NUMERIC, Sign.LEADING, Dates.TEXT_YMD,
                    Totals.FOOTER, List.of(), 3, CONTRADICTION),
            new Spec("L05", HELD_OUT, W1256, null, true, 1, Money.LATIN, Sign.PARENTHESES, Dates.TEXT_DMY,
                    Totals.FOOTER, List.of("NAME"), 0, null),
            new Spec("L06", HELD_OUT, null, "COD Report", false, 1, Money.NUMERIC, Sign.LEADING, Dates.SERIAL_1900,
                    Totals.FOOTER, List.of("ADDRESS"), 1, null),
            new Spec("L07", HELD_OUT, null, "تفاصيل التحصيل", true, 1, Money.ARABIC_INDIC, Sign.TRAILING,
                    Dates.SERIAL_1904, Totals.SUMMARY_SHEET, List.of(), 3, null),
            new Spec("L08", HELD_OUT, null, "Parcels", false, 2, Money.EUROPEAN, Sign.LEADING, Dates.CELL_D_MMM_YY,
                    Totals.SUMMARY_SHEET, List.of("PHONE"), 4, null),
            new Spec("L09", HELD_OUT, null, "كشف المندوبين", true, 2, Money.ARABIC_INDIC, Sign.PARENTHESES,
                    Dates.TEXT_DMY, Totals.HEADER_BLOCK, List.of("NAME", "PHONE", "ADDRESS"), 5, null),
            new Spec("L10", HELD_OUT, null, "أسعار المناطق", true, 1, Money.NUMERIC, Sign.LEADING, Dates.TEXT_DMY,
                    Totals.FOOTER, List.of(), 0, NOT_A_STATEMENT));

    /** A column: field key, group label of a two-row header, label. */
    record Column(String field, String group, String label) {
    }

    static final List<String> FEE_FIELDS = List.of("DELIVERY", "COD_COLLECTION", "RETURN", "REFUSAL");

    private LayoutPack() {
    }

    /** The ten layouts in id order. */
    public static List<Layout> layouts() {
        GeneratedWorld dev = WorldGenerator.generate(GeneratorConfig.defaults());
        GeneratedWorld heldOut = WorldGenerator.generate(GeneratorConfig.heldOutDefaults());
        List<Layout> out = new ArrayList<>();
        ProviderStatement hero = dev.statement("NILE", "NE-20261126", 1);
        out.add(new Layout("L01", DEV, "NILE", hero.fileName(), WorldFiles.XLSX, StatementWriters.render(hero),
                new Truth(CanonicalLines.sha256(hero, true), "SUMMARY_TOTALS", hero.lines().size(), null)));
        for (Spec s : SPECS) {
            out.add(layout(s, s.split().equals(DEV) ? dev : heldOut));
        }
        return out;
    }

    static ProviderStatement statement(Spec s, GeneratedWorld w) {
        return w.statements().stream().filter(x -> x.providerCode().equals("NILE")).toList().get(s.statement());
    }

    private static Layout layout(Spec s, GeneratedWorld w) {
        ProviderStatement st = statement(s, w);
        String name = "courier-statement-" + s.id().toLowerCase(java.util.Locale.ROOT) + (s.xlsx() ? ".xlsx" : ".csv");
        Truth truth = s.defect() != null ? new Truth(null, null, 0, s.defect())
                : new Truth(CanonicalLines.sha256(st, false), "SUMMARY_TOTALS", st.lines().size(), null);
        byte[] bytes = NOT_A_STATEMENT.equals(s.defect()) ? zonePrices(s) : s.xlsx() ? xlsx(s, st, w) : csv(s, st, w);
        return new Layout(s.id(), s.split(), "NILE", name, s.xlsx() ? WorldFiles.XLSX : "text/csv", bytes, truth);
    }

    // ---------------------------------------------------------------- columns and labels

    static List<Column> columns(Spec s) {
        boolean ar = s.arabic();
        String parcel = ar ? "الشحنة" : "Parcel";
        String fees = ar ? "رسوم الخدمة" : "Service charges";
        String money = ar ? "المستحقات" : "Settlement";
        List<Column> c = new ArrayList<>();
        c.add(new Column("AWB", parcel, ar ? "كود الشحنة" : "Tracking ID"));
        c.add(new Column("ORDER_NUMBER", parcel, ar ? "مرجع التاجر" : "Merchant Ref"));
        for (String p : s.pii()) {
            c.add(new Column(p, parcel, switch (p) {
                case "NAME" -> ar ? "اسم المستلم" : "Consignee";
                case "PHONE" -> ar ? "موبايل المستلم" : "Consignee Phone";
                default -> ar ? "العنوان" : "Drop-off Address";
            }));
        }
        c.add(new Column("EVENT_DATE", parcel, ar ? "تاريخ الحركة" : "Closed On"));
        c.add(new Column("STATUS", parcel, ar ? "النتيجة" : "Outcome"));
        c.add(new Column("DELIVERY_FEE", fees, ar ? "توصيل" : "Shipping"));
        c.add(new Column("COD_FEE", fees, ar ? "عمولة تحصيل" : "Cash Handling"));
        c.add(new Column("RETURN_FEE", fees, ar ? "إرجاع" : "RTO"));
        c.add(new Column("REFUSAL_FEE", fees, ar ? "رفض" : "Refused"));
        c.add(new Column("COD_AMOUNT", money, ar ? "المبلغ المحصل" : "Cash Collected"));
        c.add(new Column("VAT", money, ar ? "ض.ق.م" : "Tax"));
        c.add(new Column("NET_AMOUNT", money, ar ? "صافي التاجر" : "Merchant Payout"));
        return c;
    }

    /** Labels of the meta block and the totals. */
    static String label(Spec s, String key) {
        boolean ar = s.arabic();
        return switch (key) {
            case "REF" -> ar ? "كشف رقم" : "Statement Ref";
            case "FROM" -> ar ? "من يوم" : "From";
            case "TO" -> ar ? "حتى يوم" : "Until";
            case "COUNT" -> ar ? "عدد البوالص" : "Parcels Count";
            case "COD" -> ar ? "جملة المحصل" : "Total Cash";
            case "FEES" -> ar ? "جملة الرسوم" : "Total Charges";
            case "VAT" -> ar ? "جملة الضريبة" : "Total Tax";
            case "NET" -> ar ? "الصافي المحول" : "Payout Total";
            case "FOOTER" -> ar ? "الإجمالي" : "Grand Total";
            default -> throw new IllegalArgumentException(key);
        };
    }

    static final List<String> TOTAL_KEYS = List.of("COUNT", "COD", "FEES", "VAT", "NET");

    /** 1-based first header row: the meta block, a blank row in workbooks, then the header. */
    static int headerRow(Spec s) {
        return 3 + (s.totals() == Totals.HEADER_BLOCK ? TOTAL_KEYS.size() : 0) + (s.xlsx() ? 2 : 1);
    }

    // ---------------------------------------------------------------- values

    /** Long = amount in minor units, Integer = count, LocalDate, String. */
    private static List<List<Object>> rows(Spec s, ProviderStatement st, GeneratedWorld w) {
        Map<String, Order> orders = w.orders().stream().collect(Collectors.toMap(Order::reference, o -> o));
        Map<Long, Customer> customers = w.customers().stream().collect(Collectors.toMap(Customer::id, c -> c));
        List<List<Object>> out = new ArrayList<>();
        for (StatementLine l : st.lines()) {
            Customer c = customers.get(orders.get(l.orderRef()).customerId());
            out.add(columns(s).stream().map(col -> (Object) switch (col.field()) {
                case "AWB" -> l.awb();
                case "ORDER_NUMBER" -> l.orderRef();
                case "NAME" -> c.name();
                case "PHONE" -> c.phone();
                case "ADDRESS" -> c.address1() + ", " + c.city();
                case "EVENT_DATE" -> l.eventDate();
                case "STATUS" -> s.arabic() ? StatementWriters.nileStatus(l) : StatementWriters.shipHubStatus(l);
                case "DELIVERY_FEE" -> l.fee("DELIVERY");
                case "COD_FEE" -> l.fee("COD_COLLECTION");
                case "RETURN_FEE" -> l.fee("RETURN");
                case "REFUSAL_FEE" -> l.fee("REFUSAL");
                case "COD_AMOUNT" -> l.codMinor();
                case "VAT" -> l.vatMinor();
                default -> l.netMinor();
            }).toList());
        }
        return out;
    }

    private static Map<String, Object> totals(Spec s, ProviderStatement st) {
        // the contradicting file claims cash its lines do not carry
        long off = CONTRADICTION.equals(s.defect()) ? 73_150 : 0;
        Map<String, Object> t = new LinkedHashMap<>();
        t.put("COUNT", st.lines().size() + (off == 0 ? 0 : 2));
        t.put("COD", st.codMinor() + off);
        t.put("FEES", st.feesNetMinor());
        t.put("VAT", st.vatMinor());
        t.put("NET", st.netMinor() + off);
        return t;
    }

    private static List<Object> footer(Spec s, ProviderStatement st) {
        Map<String, Object> t = totals(s, st);
        List<Object> row = new ArrayList<>();
        for (Column c : columns(s)) {
            row.add(switch (c.field()) {
                case "AWB" -> label(s, "FOOTER");
                case "ORDER_NUMBER" -> t.get("COUNT");
                case "DELIVERY_FEE" -> st.fee("DELIVERY");
                case "COD_FEE" -> st.fee("COD_COLLECTION");
                case "RETURN_FEE" -> st.fee("RETURN");
                case "REFUSAL_FEE" -> st.fee("REFUSAL");
                case "COD_AMOUNT" -> t.get("COD");
                case "VAT" -> t.get("VAT");
                case "NET_AMOUNT" -> t.get("NET");
                default -> "";
            });
        }
        return row;
    }

    private static List<List<Object>> meta(Spec s, ProviderStatement st) {
        List<List<Object>> out = new ArrayList<>();
        out.add(List.of(label(s, "REF"), st.statementRef()));
        out.add(List.of(label(s, "FROM"), st.periodStart()));
        out.add(List.of(label(s, "TO"), st.periodEnd()));
        if (s.totals() == Totals.HEADER_BLOCK) {
            totals(s, st).forEach((k, v) -> out.add(List.of(label(s, k), v)));
        }
        return out;
    }

    static String amount(Spec s, long minor) {
        String text = Amounts.grouped(Math.abs(minor));
        text = switch (s.money()) {
            case EUROPEAN -> text.replace(',', '_').replace('.', ',').replace('_', '.');
            case ARABIC_INDIC, EXTENDED -> digits(s, text.replace(',', Amounts.ARABIC_THOUSANDS)
                    .replace('.', Amounts.ARABIC_DECIMAL));
            default -> text;
        };
        if (minor >= 0) {
            return text;
        }
        return switch (s.sign()) {
            case LEADING -> "-" + text;
            case PARENTHESES -> "(" + text + ")";
            case TRAILING -> text + "-";
        };
    }

    private static String digits(Spec s, String text) {
        int zero = s.money() == Money.ARABIC_INDIC ? 0x0660 : s.money() == Money.EXTENDED ? 0x06F0 : '0';
        StringBuilder b = new StringBuilder();
        for (char c : text.toCharArray()) {
            b.append(c >= '0' && c <= '9' ? (char) (zero + c - '0') : c);
        }
        return b.toString();
    }

    private static String dateText(Spec s, LocalDate d) {
        return digits(s, s.dates() == Dates.TEXT_YMD ? d.toString() : d.format(StatementWriters.DMY));
    }

    // ---------------------------------------------------------------- CSV

    private static byte[] csv(Spec s, ProviderStatement st, GeneratedWorld w) {
        List<List<Object>> grid = new ArrayList<>(meta(s, st));
        grid.add(columns(s).stream().map(c -> (Object) c.label()).toList());
        grid.addAll(rows(s, st, w));
        grid.add(footer(s, st));
        StringBuilder sb = new StringBuilder();
        // the European layout separates fields with a semicolon, as its decimal comma demands
        CSVFormat format = CSVFormat.RFC4180.builder().setDelimiter(s.money() == Money.EUROPEAN ? ';' : ',').get();
        try (CSVPrinter p = new CSVPrinter(sb, format)) {
            for (List<Object> row : grid) {
                p.printRecord(row.stream().map(v -> switch (v) {
                    case Long minor -> amount(s, minor);
                    case LocalDate d -> dateText(s, d);
                    default -> v.toString();
                }).toList());
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return sb.toString().getBytes(s.csv());
    }

    // ---------------------------------------------------------------- XLSX

    private static byte[] xlsx(Spec s, ProviderStatement st, GeneratedWorld w) {
        try (StatementWriters.Book b = new StatementWriters.Book("d-mmm-yy")) {
            if (s.dates() == Dates.SERIAL_1904) {
                b.wb.getCTWorkbook().getWorkbookPr().setDate1904(true);
            }
            XSSFSheet sh = b.wb.createSheet(s.sheet());
            sh.setRightToLeft(s.arabic());
            int r = 0;
            for (List<Object> m : meta(s, st)) {
                write(b, s, b.row(sh, r++), m);
            }
            r = headerRow(s) - 1;
            List<Column> cols = columns(s);
            if (s.headerRows() == 2) {
                XSSFRow top = b.row(sh, r);
                for (int from = 0; from < cols.size();) {
                    int to = from;
                    while (to + 1 < cols.size() && cols.get(to + 1).group().equals(cols.get(from).group())) {
                        to++;
                    }
                    for (int i = from; i <= to; i++) {
                        b.textStyled(top, i, i == from ? cols.get(i).group() : "", b.header);
                    }
                    sh.addMergedRegion(new CellRangeAddress(r, r, from, to));
                    from = to + 1;
                }
                r++;
            }
            b.header(b.row(sh, r++), cols.stream().map(Column::label).toList());
            for (List<Object> row : rows(s, st, w)) {
                write(b, s, b.row(sh, r++), row);
            }
            if (s.totals() == Totals.FOOTER) {
                write(b, s, b.row(sh, r), footer(s, st));
            }
            int[] widths = new int[cols.size()];
            Arrays.fill(widths, 15);
            b.widths(sh, widths);
            if (s.totals() == Totals.SUMMARY_SHEET) {
                XSSFSheet sum = b.wb.createSheet(s.arabic() ? "الخلاصة" : "Summary");
                sum.setRightToLeft(s.arabic());
                int i = 0;
                for (Map.Entry<String, Object> t : totals(s, st).entrySet()) {
                    write(b, s, b.row(sum, i++), List.of(label(s, t.getKey()), t.getValue()));
                }
                b.widths(sum, 20, 20);
            }
            return b.finish("Courier statement " + s.id(), "Mizan eval pack (fictional)",
                    StatementWriters.stamp(st.statementDate()));
        }
    }

    private static void write(StatementWriters.Book b, Spec s, XSSFRow row, List<Object> values) {
        for (int i = 0; i < values.size(); i++) {
            switch (values.get(i)) {
                case Long minor when s.money() == Money.NUMERIC -> b.amount(row, i, minor);
                case Long minor -> b.textStyled(row, i, amount(s, minor), b.text);
                case Integer n when s.money() == Money.NUMERIC -> b.number(row, i, n);
                case Integer n -> b.textStyled(row, i, digits(s, n.toString()), b.text);
                case LocalDate d -> {
                    switch (s.dates()) {
                        case CELL_D_MMM_YY -> b.date(row, i, d);
                        case SERIAL_1900, SERIAL_1904 -> {
                            LocalDate epoch = s.dates() == Dates.SERIAL_1900 ? LocalDate.of(1899, 12, 30)
                                    : LocalDate.of(1904, 1, 1);
                            XSSFCell c = row.createCell(i);
                            c.setCellValue(ChronoUnit.DAYS.between(epoch, d));
                        }
                        default -> b.textStyled(row, i, dateText(s, d), b.text);
                    }
                }
                case String t when t.isEmpty() -> {
                }
                default -> b.text(row, i, values.get(i).toString());
            }
        }
    }

    /** A workbook that is no statement: the courier's zone prices. */
    private static byte[] zonePrices(Spec s) {
        try (StatementWriters.Book b = new StatementWriters.Book("dd/mm/yyyy")) {
            XSSFSheet sh = b.wb.createSheet(s.sheet());
            sh.setRightToLeft(true);
            b.header(b.row(sh, 0), List.of("المنطقة", "المحافظة", "حتى ١ كجم", "حتى ٢ كجم", "حتى ٣ كجم", "ملاحظات"));
            int r = 1;
            for (Contract c : Contract.loadAll().values()) {
                if (!List.of("NILE", "LOTUS", "CANAL").contains(c.code())) {
                    continue;
                }
                for (String zone : List.of("CAIRO", "ALEX", "DELTA", "CANAL", "UPPER")) {
                    XSSFRow row = b.row(sh, r++);
                    b.text(row, 0, zone);
                    b.text(row, 1, switch (zone) {
                        case "CAIRO" -> "القاهرة والجيزة";
                        case "ALEX" -> "الإسكندرية";
                        case "DELTA" -> "الدلتا";
                        case "CANAL" -> "مدن القناة";
                        default -> "الصعيد";
                    });
                    for (int kg = 1; kg <= 3; kg++) {
                        b.amount(row, 1 + kg, c.deliveryFee(zone, kg * 1000));
                    }
                    b.text(row, 5, c.code());
                }
            }
            return b.finish("Zone prices " + s.id(), "Mizan eval pack (fictional)",
                    StatementWriters.stamp(GeneratorConfig.MONTH_END));
        }
    }
}
