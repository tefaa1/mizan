package app.mizan.seed.generator;

import app.mizan.seed.generator.GeneratedWorld.BankBalanceItem;
import app.mizan.seed.generator.GeneratedWorld.BankLine;
import app.mizan.seed.generator.GeneratedWorld.BankStatement;
import app.mizan.seed.generator.GeneratedWorld.ClaimResponseLine;
import app.mizan.seed.generator.GeneratedWorld.GoLive;
import app.mizan.seed.generator.GeneratedWorld.PendingCodItem;
import app.mizan.seed.generator.GeneratedWorld.ProviderStatement;
import app.mizan.seed.generator.GeneratedWorld.RemittanceInTransitItem;
import app.mizan.seed.generator.GeneratedWorld.StatementLine;
import app.mizan.seed.generator.GeneratedWorld.TbLine;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVPrinter;
import org.apache.poi.ooxml.POIXMLProperties;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.HorizontalAlignment;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFCell;
import org.apache.poi.xssf.usermodel.XSSFFont;
import org.apache.poi.xssf.usermodel.XSSFRow;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

/** Renders every provider, bank, claim and go-live layout of docs/spec/generator.md section 3 to bytes. */
public final class StatementWriters {

    // ---------------------------------------------------------------- layout constants (documented, tested)

    public static final List<String> SWIFT_HEADER = List.of("Statement No", "Statement Date", "AWB", "Order No",
            "Event Date", "Status", "Return Reason", "Weight (kg)", "COD Amount", "Delivery Fee", "COD Fee",
            "Return Fee", "Refusal Fee", "VAT", "Net Payable");

    public static final String NILE_V1_SHEET = "كشف حساب";
    public static final List<String> NILE_V1_HEADER = List.of("رقم البوليصة", "رقم الطلب", "تاريخ التسليم", "الحالة",
            "مبلغ التحصيل", "رسوم الشحن", "رسوم التحصيل", "رسوم المرتجع", "رسوم رفض الاستلام",
            "ضريبة القيمة المضافة", "الصافي");
    public static final List<String> NILE_SUMMARY_LABELS_V1 = List.of("رقم الكشف", "من تاريخ", "إلى تاريخ",
            "عدد الشحنات", "إجمالي التحصيل", "إجمالي الرسوم", "إجمالي الضريبة", "صافي المستحق");

    public static final String NILE_V2_DATA_SHEET = "تفاصيل الشحنات";
    public static final String NILE_V2_SUMMARY_SHEET = "ملخص";
    public static final List<String> NILE_V2_HEADER_ROW1 = List.of("م", "بيانات الشحنة", "", "", "",
            "مبلغ التحصيل", "الرسوم", "", "", "", "الإجمالي", "");
    public static final List<String> NILE_V2_HEADER_ROW2 = List.of("", "رقم البوليصة", "رقم الطلب",
            "تاريخ التسليم", "الحالة", "", "الشحن", "التحصيل", "المرتجع", "رفض الاستلام", "الضريبة", "الصافي");
    public static final List<String> NILE_V2_MERGED_RANGES = List.of("A1:A2", "B1:E1", "F1:F2", "G1:J1", "K1:L1");
    public static final List<String> NILE_SUMMARY_LABELS_V2 = List.of("رقم الكشف", "الفترة من", "الفترة إلى",
            "عدد الشحنات", "إجمالي التحصيل", "إجمالي الرسوم", "إجمالي الضريبة", "صافي المستحق");

    public static final String SHIPHUB_SHEET = "Statement";
    public static final List<String> SHIPHUB_HEADER = List.of("AWB", "Carrier", "Merchant Order", "Event Date",
            "Status", "Zone", "Weight (kg)", "COD Collected", "Delivery Fee", "COD Fee", "Return Fee", "Refusal Fee",
            "Aggregator Fee", "VAT", "Net");
    public static final int SHIPHUB_HEADER_ROW = 8;

    public static final String PCB_SHEET = "كشف الحساب";
    public static final List<String> PCB_HEADER = List.of("التاريخ", "تاريخ القيمة", "البيان", "مدين", "دائن",
            "الرصيد");
    public static final int PCB_HEADER_ROW = 7;

    public static final List<String> CLAIM_RESPONSE_HEADER = List.of("Swift Ticket", "AWB", "Decision",
            "Reason Code", "Claimed Amount", "Accepted Amount", "Response Date");

    static final DateTimeFormatter DMY = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    private StatementWriters() {
    }

    // ---------------------------------------------------------------- statuses

    static String swiftStatus(StatementLine l) {
        return switch (l.status()) {
            case "DELIVERED" -> "DELIVERED";
            case "PARTIALLY_DELIVERED" -> "PARTIALLY DELIVERED";
            default -> "RETURNED";
        };
    }

    static String nileStatus(StatementLine l) {
        return switch (l.kind()) {
            case "EXCHANGE" -> "استبدال";
            case "RETURN_PICKUP" -> "استرجاع";
            case "CASH_COLLECTION" -> "تحصيل نقدي";
            default -> switch (l.status()) {
                case "DELIVERED" -> "تم التسليم";
                case "PARTIALLY_DELIVERED" -> "تسليم جزئي";
                default -> "REFUSED".equals(l.returnReason()) ? "رفض الاستلام" : "مرتجع - تعذر التسليم";
            };
        };
    }

    static String shipHubStatus(StatementLine l) {
        return switch (l.kind()) {
            case "EXCHANGE" -> "Exchange";
            case "RETURN_PICKUP" -> "Return Pickup";
            case "CASH_COLLECTION" -> "Cash Collection";
            default -> switch (l.status()) {
                case "DELIVERED" -> "Delivered";
                case "PARTIALLY_DELIVERED" -> "Partially Delivered";
                default -> "REFUSED".equals(l.returnReason()) ? "Refused" : "Returned - Unreachable";
            };
        };
    }

    // ---------------------------------------------------------------- CSV

    static byte[] csv(List<List<String>> rows) {
        StringBuilder sb = new StringBuilder();
        try (CSVPrinter p = new CSVPrinter(sb, CSVFormat.RFC4180)) {
            for (List<String> r : rows) {
                p.printRecord(r);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    /** Swift Courier monthly CSV: one header row, one row per line, a TOTAL footer row; CRLF, UTF-8, no BOM. */
    public static byte[] swiftCsv(ProviderStatement s) {
        List<List<String>> rows = new ArrayList<>();
        rows.add(SWIFT_HEADER);
        for (StatementLine l : s.lines()) {
            rows.add(List.of(s.statementRef(), s.statementDate().toString(), l.awb(), l.orderRef(),
                    l.eventDate().toString(), swiftStatus(l), l.returnReason() == null ? "" : l.returnReason(),
                    Amounts.kg(l.weightGrams()), Amounts.plain(l.codMinor()), Amounts.plain(l.fee("DELIVERY")),
                    Amounts.plain(l.fee("COD_COLLECTION")), Amounts.plain(l.fee("RETURN")),
                    Amounts.plain(l.fee("REFUSAL")), Amounts.plain(l.vatMinor()), Amounts.plain(l.netMinor())));
        }
        rows.add(List.of("TOTAL", "", Integer.toString(s.lines().size()), "", "", "", "", "",
                Amounts.plain(s.codMinor()), Amounts.plain(s.fee("DELIVERY")), Amounts.plain(s.fee("COD_COLLECTION")),
                Amounts.plain(s.fee("RETURN")), Amounts.plain(s.fee("REFUSAL")), Amounts.plain(s.vatMinor()),
                Amounts.plain(s.netMinor())));
        return csv(rows);
    }

    public static byte[] claimResponseCsv(List<ClaimResponseLine> lines) {
        List<List<String>> rows = new ArrayList<>();
        rows.add(CLAIM_RESPONSE_HEADER);
        for (ClaimResponseLine c : lines) {
            rows.add(List.of(c.ticket(), c.awb(), c.decision(), c.reasonCode(), Amounts.plain(c.claimedMinor()),
                    Amounts.plain(c.acceptedMinor()), c.responseDate().toString()));
        }
        rows.add(List.of("TOTAL", Integer.toString(lines.size()), "", "",
                Amounts.plain(lines.stream().mapToLong(ClaimResponseLine::claimedMinor).sum()),
                Amounts.plain(lines.stream().mapToLong(ClaimResponseLine::acceptedMinor).sum()), ""));
        return csv(rows);
    }

    public static byte[] openingTb(GoLive g) {
        List<List<String>> rows = new ArrayList<>();
        rows.add(List.of("account_code", "account_name", "debit", "credit"));
        for (TbLine t : g.trialBalance()) {
            rows.add(List.of(t.accountCode(), t.accountName(), Amounts.plain(t.debitMinor()),
                    Amounts.plain(t.creditMinor())));
        }
        return csv(rows);
    }

    public static byte[] openingPendingCod(GoLive g) {
        List<List<String>> rows = new ArrayList<>();
        rows.add(List.of("account_code", "provider_code", "awb", "order_number", "delivered_on", "cod_amount",
                "currency"));
        for (PendingCodItem p : g.pendingCod()) {
            rows.add(List.of(p.accountCode(), p.providerCode(), p.awb(), p.orderRef(), p.deliveredOn().toString(),
                    Amounts.plain(p.codMinor()), GeneratorConfig.CURRENCY));
        }
        return csv(rows);
    }

    public static byte[] openingRemittancesInTransit(GoLive g) {
        List<List<String>> rows = new ArrayList<>();
        rows.add(List.of("account_code", "provider_code", "statement_ref", "period_start", "period_end",
                "statement_date", "net_amount", "currency"));
        for (RemittanceInTransitItem r : g.remittancesInTransit()) {
            rows.add(List.of(r.accountCode(), r.providerCode(), r.statementRef(), r.periodStart().toString(),
                    r.periodEnd().toString(), r.statementDate().toString(), Amounts.plain(r.netMinor()),
                    GeneratorConfig.CURRENCY));
        }
        return csv(rows);
    }

    public static byte[] openingBankBalances(GoLive g) {
        List<List<String>> rows = new ArrayList<>();
        rows.add(List.of("account_code", "money_account_code", "bank_name", "balance_date", "balance", "currency"));
        for (BankBalanceItem b : g.bankBalances()) {
            rows.add(List.of(b.accountCode(), b.moneyAccountCode(), b.bankName(), b.balanceDate().toString(),
                    Amounts.plain(b.balanceMinor()), GeneratorConfig.CURRENCY));
        }
        return csv(rows);
    }

    // ---------------------------------------------------------------- XLSX helpers

    static final class Book implements AutoCloseable {
        final XSSFWorkbook wb = new XSSFWorkbook();
        final CellStyle money;
        final CellStyle date;
        final CellStyle weight;
        final CellStyle integer;
        final CellStyle header;
        final CellStyle text;

        Book(String dateFormat) {
            var df = wb.createDataFormat();
            money = wb.createCellStyle();
            money.setDataFormat(df.getFormat("#,##0.00"));
            date = wb.createCellStyle();
            date.setDataFormat(df.getFormat(dateFormat));
            date.setAlignment(HorizontalAlignment.CENTER);
            weight = wb.createCellStyle();
            weight.setDataFormat(df.getFormat("0.00"));
            integer = wb.createCellStyle();
            integer.setDataFormat(df.getFormat("0"));
            header = wb.createCellStyle();
            XSSFFont bold = wb.createFont();
            bold.setBold(true);
            header.setFont(bold);
            header.setAlignment(HorizontalAlignment.CENTER);
            header.setWrapText(true);
            text = wb.createCellStyle();
            text.setDataFormat(df.getFormat("@"));
        }

        XSSFRow row(XSSFSheet sheet, int index) {
            XSSFRow r = sheet.getRow(index);
            return r == null ? sheet.createRow(index) : r;
        }

        void text(XSSFRow r, int col, String value) {
            if (value != null) {
                r.createCell(col).setCellValue(value);
            }
        }

        void textStyled(XSSFRow r, int col, String value, CellStyle style) {
            XSSFCell c = r.createCell(col);
            c.setCellValue(value);
            c.setCellStyle(style);
        }

        void amount(XSSFRow r, int col, long minor) {
            XSSFCell c = r.createCell(col);
            c.setCellValue(Amounts.decimal(minor).doubleValue());
            c.setCellStyle(money);
        }

        void number(XSSFRow r, int col, long value) {
            XSSFCell c = r.createCell(col);
            c.setCellValue(value);
            c.setCellStyle(integer);
        }

        void date(XSSFRow r, int col, LocalDate d) {
            XSSFCell c = r.createCell(col);
            c.setCellValue(d);
            c.setCellStyle(date);
        }

        void header(XSSFRow r, List<String> labels) {
            for (int i = 0; i < labels.size(); i++) {
                XSSFCell c = r.createCell(i);
                c.setCellValue(labels.get(i));
                c.setCellStyle(header);
            }
        }

        void widths(XSSFSheet sheet, int... chars) {
            for (int i = 0; i < chars.length; i++) {
                sheet.setColumnWidth(i, chars[i] * 256);
            }
        }

        byte[] finish(String title, String creator, LocalDateTime createdLocal) {
            POIXMLProperties.CoreProperties core = wb.getProperties().getCoreProperties();
            Date stamp = Date.from(createdLocal.atZone(WebhookBuilder.CAIRO).toInstant());
            core.setCreated(Optional.of(stamp));
            core.setModified(Optional.of(stamp));
            core.setCreator(creator);
            core.setLastModifiedByUser(creator);
            core.setTitle(title);
            core.setRevision("1");
            try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                wb.write(out);
                return DeterministicZip.normalize(out.toByteArray());
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }

        @Override
        public void close() {
            try {
                wb.close();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
    }

    /** The fixed document timestamp of a generated file: 09:00 Cairo time on its statement date. */
    static LocalDateTime stamp(LocalDate d) {
        return d.atTime(9, 0);
    }

    // ---------------------------------------------------------------- Nile (old layout)

    /**
     * Nile Express twice-weekly XLSX (old layout): one RTL sheet {@value #NILE_V1_SHEET}, header row 1, data from row
     * 2, one empty row, then an 8-row summary block (labels in column A, values in column B). Amounts are numeric
     * cells ({@code #,##0.00}), dates are date cells ({@code dd/mm/yyyy}).
     */
    public static byte[] nileV1(ProviderStatement s) {
        try (Book b = new Book("dd/mm/yyyy")) {
            XSSFSheet sh = b.wb.createSheet(NILE_V1_SHEET);
            sh.setRightToLeft(true);
            b.header(b.row(sh, 0), NILE_V1_HEADER);
            int r = 1;
            for (StatementLine l : s.lines()) {
                XSSFRow row = b.row(sh, r++);
                b.text(row, 0, l.awb());
                b.text(row, 1, l.orderRef());
                b.date(row, 2, l.eventDate());
                b.text(row, 3, nileStatus(l));
                b.amount(row, 4, l.codMinor());
                b.amount(row, 5, l.fee("DELIVERY"));
                b.amount(row, 6, l.fee("COD_COLLECTION"));
                b.amount(row, 7, l.fee("RETURN"));
                b.amount(row, 8, l.fee("REFUSAL"));
                b.amount(row, 9, l.vatMinor());
                b.amount(row, 10, l.netMinor());
            }
            r++; // one empty row
            List<String> labels = NILE_SUMMARY_LABELS_V1;
            XSSFRow ref = b.row(sh, r);
            b.textStyled(ref, 0, labels.get(0), b.header);
            b.text(ref, 1, s.statementRef());
            XSSFRow from = b.row(sh, r + 1);
            b.textStyled(from, 0, labels.get(1), b.header);
            b.date(from, 1, s.periodStart());
            XSSFRow to = b.row(sh, r + 2);
            b.textStyled(to, 0, labels.get(2), b.header);
            b.date(to, 1, s.periodEnd());
            XSSFRow count = b.row(sh, r + 3);
            b.textStyled(count, 0, labels.get(3), b.header);
            b.number(count, 1, s.lines().size());
            long[] totals = {s.codMinor(), s.feesNetMinor(), s.vatMinor(), s.netMinor()};
            for (int i = 0; i < totals.length; i++) {
                XSSFRow t = b.row(sh, r + 4 + i);
                b.textStyled(t, 0, labels.get(4 + i), b.header);
                b.amount(t, 1, totals[i]);
            }
            b.widths(sh, 16, 12, 14, 20, 14, 12, 12, 12, 16, 18, 14);
            sh.createFreezePane(0, 1);
            return b.finish("كشف حساب " + s.statementRef(), "Nile Express (fictional)", stamp(s.statementDate()));
        }
    }

    // ---------------------------------------------------------------- Nile (new, hard layout)

    /**
     * Nile Express's new layout (26-30 Nov): RTL data sheet {@value #NILE_V2_DATA_SHEET} with two merged header
     * rows, data from row 3, serial and order numbers and every amount as Arabic-Indic text (negatives in
     * parentheses), dates as dd/MM/yyyy text; totals only on the RTL summary sheet {@value #NILE_V2_SUMMARY_SHEET}.
     */
    public static byte[] nileV2(ProviderStatement s) {
        try (Book b = new Book("dd/mm/yyyy")) {
            XSSFSheet sh = b.wb.createSheet(NILE_V2_DATA_SHEET);
            sh.setRightToLeft(true);
            XSSFRow h1 = b.row(sh, 0);
            XSSFRow h2 = b.row(sh, 1);
            for (int i = 0; i < NILE_V2_HEADER_ROW1.size(); i++) {
                b.textStyled(h1, i, NILE_V2_HEADER_ROW1.get(i), b.header);
                b.textStyled(h2, i, NILE_V2_HEADER_ROW2.get(i), b.header);
            }
            for (String range : NILE_V2_MERGED_RANGES) {
                sh.addMergedRegion(CellRangeAddress.valueOf(range));
            }
            int r = 2;
            for (StatementLine l : s.lines()) {
                XSSFRow row = b.row(sh, r++);
                b.textStyled(row, 0, Amounts.arabicIndicInteger(l.lineNo()), b.text);
                b.textStyled(row, 1, l.awb(), b.text);
                b.textStyled(row, 2, Amounts.arabicIndicInteger(Long.parseLong(l.orderRef().substring(2))), b.text);
                b.textStyled(row, 3, l.eventDate().format(DMY), b.text);
                b.textStyled(row, 4, nileStatus(l), b.text);
                long[] amounts = {l.codMinor(), l.fee("DELIVERY"), l.fee("COD_COLLECTION"), l.fee("RETURN"),
                        l.fee("REFUSAL"), l.vatMinor(), l.netMinor()};
                for (int i = 0; i < amounts.length; i++) {
                    b.textStyled(row, 5 + i, Amounts.arabicIndic(amounts[i]), b.text);
                }
            }
            b.widths(sh, 6, 16, 10, 13, 20, 14, 10, 10, 10, 12, 10, 14);
            sh.createFreezePane(0, 2);
            XSSFSheet sum = b.wb.createSheet(NILE_V2_SUMMARY_SHEET);
            sum.setRightToLeft(true);
            List<String> values = List.of(s.statementRef(), s.periodStart().format(DMY), s.periodEnd().format(DMY),
                    Amounts.arabicIndicInteger(s.lines().size()), Amounts.arabicIndic(s.codMinor()),
                    Amounts.arabicIndic(s.feesNetMinor()), Amounts.arabicIndic(s.vatMinor()),
                    Amounts.arabicIndic(s.netMinor()));
            for (int i = 0; i < values.size(); i++) {
                XSSFRow row = b.row(sum, i);
                b.textStyled(row, 0, NILE_SUMMARY_LABELS_V2.get(i), b.header);
                b.textStyled(row, 1, values.get(i), b.text);
            }
            b.widths(sum, 18, 20);
            return b.finish("كشف حساب " + s.statementRef(), "Nile Express (fictional)", stamp(s.statementDate()));
        }
    }

    // ---------------------------------------------------------------- ShipHub

    /**
     * ShipHub weekly XLSX: sheet {@value #SHIPHUB_SHEET}; title in A1, key/value block A2:B6, header in row 8, data
     * from row 9, TOTAL footer row (line count in column B, sums in H..O). Dates are date cells (yyyy-mm-dd).
     */
    public static byte[] shipHub(ProviderStatement s) {
        try (Book b = new Book("yyyy-mm-dd")) {
            XSSFSheet sh = b.wb.createSheet(SHIPHUB_SHEET);
            b.textStyled(b.row(sh, 0), 0, "ShipHub Egypt - Merchant Settlement Statement (fictional)", b.header);
            String[][] meta = {{"Statement No", s.statementRef()}, {"Merchant", "Sahra Botanicals Egypt (fictional)"}};
            for (int i = 0; i < meta.length; i++) {
                XSSFRow row = b.row(sh, 1 + i);
                b.textStyled(row, 0, meta[i][0], b.header);
                b.text(row, 1, meta[i][1]);
            }
            LocalDate[] dates = {s.periodStart(), s.periodEnd(), s.statementDate()};
            String[] labels = {"Period From", "Period To", "Statement Date"};
            for (int i = 0; i < dates.length; i++) {
                XSSFRow row = b.row(sh, 3 + i);
                b.textStyled(row, 0, labels[i], b.header);
                b.date(row, 1, dates[i]);
            }
            b.header(b.row(sh, SHIPHUB_HEADER_ROW - 1), SHIPHUB_HEADER);
            int r = SHIPHUB_HEADER_ROW;
            for (StatementLine l : s.lines()) {
                XSSFRow row = b.row(sh, r++);
                b.text(row, 0, l.awb());
                b.text(row, 1, l.carrierCode());
                b.text(row, 2, l.orderRef());
                b.date(row, 3, l.eventDate());
                b.text(row, 4, shipHubStatus(l));
                b.text(row, 5, l.zone());
                XSSFCell w = row.createCell(6);
                w.setCellValue(l.weightGrams() / 1000.0);
                w.setCellStyle(b.weight);
                long[] amounts = {l.codMinor(), l.fee("DELIVERY"), l.fee("COD_COLLECTION"), l.fee("RETURN"),
                        l.fee("REFUSAL"), l.fee("OTHER"), l.vatMinor(), l.netMinor()};
                for (int i = 0; i < amounts.length; i++) {
                    b.amount(row, 7 + i, amounts[i]);
                }
            }
            XSSFRow total = b.row(sh, r);
            b.textStyled(total, 0, "TOTAL", b.header);
            b.number(total, 1, s.lines().size());
            long[] sums = {s.codMinor(), s.fee("DELIVERY"), s.fee("COD_COLLECTION"), s.fee("RETURN"),
                    s.fee("REFUSAL"), s.fee("OTHER"), s.vatMinor(), s.netMinor()};
            for (int i = 0; i < sums.length; i++) {
                b.amount(total, 7 + i, sums[i]);
            }
            b.widths(sh, 16, 10, 15, 12, 22, 8, 11, 14, 12, 10, 11, 12, 14, 10, 14);
            return b.finish("ShipHub statement " + s.statementRef(), "ShipHub (fictional)", stamp(s.statementDate()));
        }
    }

    // ---------------------------------------------------------------- PCB bank XLSX

    /**
     * Pyramid Commercial Bank (fictional) monthly XLSX: RTL sheet {@value #PCB_SHEET}; bank/account block in rows
     * 1-5, header in row 7, the opening-balance row, one row per transaction, then a totals row and a closing row.
     */
    public static byte[] pcbXlsx(BankStatement s) {
        try (Book b = new Book("dd/mm/yyyy")) {
            XSSFSheet sh = b.wb.createSheet(PCB_SHEET);
            sh.setRightToLeft(true);
            b.textStyled(b.row(sh, 0), 0, s.bankNameAr(), b.header);
            b.textStyled(b.row(sh, 1), 0, "كشف حساب جاري - جنيه مصري", b.header);
            XSSFRow customer = b.row(sh, 2);
            b.textStyled(customer, 0, "اسم العميل", b.header);
            b.text(customer, 1, "صحرا بوتانيكالز مصر (شركة وهمية)");
            XSSFRow account = b.row(sh, 3);
            b.textStyled(account, 0, "رقم الحساب", b.header);
            b.text(account, 1, s.accountNumber());
            XSSFRow period = b.row(sh, 4);
            b.textStyled(period, 0, "الفترة", b.header);
            b.text(period, 1, "من " + s.periodStart().format(DMY) + " إلى " + s.periodEnd().format(DMY));
            b.textStyled(period, 2, "العملة", b.header);
            b.text(period, 3, "EGP");
            b.header(b.row(sh, PCB_HEADER_ROW - 1), PCB_HEADER);
            int r = PCB_HEADER_ROW;
            XSSFRow opening = b.row(sh, r++);
            b.date(opening, 0, s.periodStart());
            b.text(opening, 2, "رصيد افتتاحي");
            b.amount(opening, 5, s.openingMinor());
            for (BankLine l : s.lines()) {
                XSSFRow row = b.row(sh, r++);
                b.date(row, 0, l.bookingDate());
                b.date(row, 1, l.valueDate());
                b.text(row, 2, l.narration());
                if (l.amountMinor() < 0) {
                    b.amount(row, 3, -l.amountMinor());
                } else {
                    b.amount(row, 4, l.amountMinor());
                }
                b.amount(row, 5, l.balanceAfterMinor());
            }
            XSSFRow totals = b.row(sh, r++);
            b.textStyled(totals, 2, "إجمالي الحركات", b.header);
            b.amount(totals, 3, s.debitsMinor());
            b.amount(totals, 4, s.creditsMinor());
            XSSFRow closing = b.row(sh, r);
            b.textStyled(closing, 2, "رصيد ختامي", b.header);
            b.amount(closing, 5, s.closingMinor());
            b.widths(sh, 13, 13, 52, 15, 15, 17);
            return b.finish(s.bankNameAr() + " " + s.statementRef(), s.bankNameEn(), stamp(s.periodEnd().plusDays(1)));
        }
    }

    // ---------------------------------------------------------------- MT940

    static final DateTimeFormatter YYMMDD = DateTimeFormatter.ofPattern("yyMMdd");
    static final DateTimeFormatter MMDD = DateTimeFormatter.ofPattern("MMdd");

    /**
     * Delta Trust Bank (fictional) MT940 (tags only, no SWIFT envelope): :20:, :25:, :28C:, :60F:, one :61:/:86: pair
     * per line, :62F:, then a line with "-". CRLF line endings, ASCII.
     */
    public static byte[] mt940(BankStatement s) {
        List<String> lines = new ArrayList<>();
        lines.add(":20:" + s.statementRef().replace("-", ""));
        lines.add(":25:DTBEEGCA/" + s.accountNumber());
        lines.add(":28C:" + s.periodEnd().getMonthValue() + "/1");
        lines.add(":60F:" + balance(s.openingMinor(), s.openingBalanceDate()));
        int n = 0;
        for (BankLine l : s.lines()) {
            n++;
            String dc = l.amountMinor() < 0 ? "D" : "C";
            String code = switch (l.category()) {
                case "BANK_CHARGES" -> "NCHG";
                default -> "NTRF";
            };
            String customerRef = l.reference() == null ? "NONREF" : l.reference();
            String bankRef = "DTB" + l.bookingDate().format(YYMMDD) + String.format("%04d", n);
            lines.add(":61:" + l.valueDate().format(YYMMDD) + l.bookingDate().format(MMDD) + dc
                    + Amounts.mt940(l.amountMinor()) + code + customerRef + "//" + bankRef);
            lines.add(":86:" + l.narration());
        }
        lines.add(":62F:" + balance(s.closingMinor(), s.periodEnd()));
        lines.add("-");
        return (String.join("\r\n", lines) + "\r\n").getBytes(StandardCharsets.US_ASCII);
    }

    private static String balance(long minor, LocalDate d) {
        return (minor < 0 ? "D" : "C") + d.format(YYMMDD) + GeneratorConfig.CURRENCY + Amounts.mt940(minor);
    }

    // ---------------------------------------------------------------- dispatch

    public static byte[] render(ProviderStatement s) {
        return switch (s.layout()) {
            case "SWIFT_CSV" -> swiftCsv(s);
            case "NILE_XLSX_V1" -> nileV1(s);
            case "NILE_XLSX_V2" -> nileV2(s);
            case "SHIPHUB_XLSX" -> shipHub(s);
            default -> throw new IllegalArgumentException(s.layout());
        };
    }

    public static byte[] render(BankStatement s) {
        return switch (s.format()) {
            case "PCB_XLSX" -> pcbXlsx(s);
            case "MT940" -> mt940(s);
            default -> throw new IllegalArgumentException(s.format());
        };
    }
}
