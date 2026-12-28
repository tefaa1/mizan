package app.mizan.disputes.internal;

import app.mizan.disputes.ExceptionType;
import app.mizan.disputes.web.EvidenceDigits;
import app.mizan.platform.text.CsvSafe;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * The evidence of a claim (docs/spec/disputes.md 9.5): the bilingual print-styled HTML pack and the CSV of the cited
 * rows. Pure and deterministic: the same input renders the same bytes; no I/O, no clock.
 */
public final class EvidencePack {

    /** The claim as the documents show it. */
    public record Claim(String number, boolean draft, String entityNameEn, String entityNameAr, String providerCode,
            String providerNameEn, String providerNameAr, String currency, LocalDate createdOn, LocalDate submittedOn,
            LocalDate responseDueOn, LocalDate periodStart, LocalDate periodEnd, Integer responseTimeBd,
            String note) {
    }

    /** One line: an exception and the rows it cites. */
    public record Line(int lineNo, String awb, String evidenceKey, ExceptionType type, String component,
            String feeType, LocalDate triggerDate, LocalDate deadlineDate, long exposureMinor, long claimedMinor,
            boolean capped, Long capMinor, String ruleName, int claimWindowBd, String summaryEn, String summaryAr,
            List<Row> rows) {

        public Line {
            rows = List.copyOf(rows);
        }
    }

    /** A cited row: its source (STATEMENT_LINE, COURIER_STATUS, BANK_LINE, CONTRACT, ...), reference and fields. */
    public record Row(String source, String reference, Map<String, String> fields) {

        public Row {
            fields = new LinkedHashMap<>(fields == null ? Map.of() : fields);
        }
    }

    static final List<String> CSV_COLUMNS = List.of("Claim", "Line", "AWB", "Exception type", "Claimed", "Currency",
            "Source", "Reference");

    private EvidencePack() {
    }

    // --- CSV -----------------------------------------------------------------------------------------------------------

    /**
     * The CSV: UTF-8 with a byte order mark, CRLF, RFC 4180 quoting, one row per cited row (a line without rows gets
     * one). Every cell is written through {@link CsvSafe#text} or as a non-negative plain number, so no cell starts with
     * an unescaped {@code = + - @}.
     */
    public static byte[] csv(Claim claim, List<Line> lines) {
        Set<String> fieldNames = new LinkedHashSet<>();
        for (Line line : lines) {
            for (Row row : line.rows()) {
                fieldNames.addAll(row.fields().keySet());
            }
        }
        StringBuilder out = new StringBuilder(CsvSafe.BOM);
        List<String> header = new ArrayList<>(CSV_COLUMNS);
        header.addAll(fieldNames);
        out.append(CsvSafe.row(header.stream().map(CsvSafe::text).toList()));
        int scale = scale(claim.currency());
        for (Line line : lines) {
            List<Row> rows = line.rows().isEmpty() ? List.of(new Row("", "", Map.of())) : line.rows();
            for (Row row : rows) {
                List<String> cells = new ArrayList<>();
                cells.add(CsvSafe.text(claim.number()));
                cells.add(CsvSafe.integer(line.lineNo()));
                cells.add(CsvSafe.text(line.awb()));
                cells.add(CsvSafe.text(line.type().name()));
                cells.add(line.claimedMinor() >= 0 ? CsvSafe.amount(line.claimedMinor(), scale)
                        : CsvSafe.text(CsvSafe.amount(line.claimedMinor(), scale)));
                cells.add(CsvSafe.text(claim.currency()));
                cells.add(CsvSafe.text(row.source()));
                cells.add(CsvSafe.text(row.reference()));
                for (String name : fieldNames) {
                    cells.add(CsvSafe.text(row.fields().get(name)));
                }
                out.append(CsvSafe.row(cells));
            }
        }
        return out.toString().getBytes(StandardCharsets.UTF_8);
    }

    // --- HTML ----------------------------------------------------------------------------------------------------------

    /** The print-styled bilingual pack: an English and an Arabic section, inline CSS, no external resources. */
    public static String html(Claim claim, List<Line> lines, EvidenceDigits digits) {
        Objects.requireNonNull(digits, "digits");
        long exposure = lines.stream().mapToLong(Line::exposureMinor).sum();
        long claimed = lines.stream().mapToLong(Line::claimedMinor).sum();
        String cur = claim.currency();
        StringBuilder h = new StringBuilder(8192);
        h.append("<!DOCTYPE html>\n<html lang=\"en\">\n<head>\n<meta charset=\"utf-8\">\n<title>")
                .append(esc("Claim " + claim.number() + " - evidence pack"))
                .append("</title>\n<style>\n").append(CSS).append("</style>\n</head>\n<body>\n")
                .append("<main class=\"pack\" data-testid=\"evidence-pack\" data-print-lang=\"bilingual\" data-digits=\"")
                .append(digits.name()).append("\" data-claim=\"").append(esc(claim.number())).append("\">\n");
        if (claim.draft()) {
            h.append("<p class=\"draft\"><span lang=\"en\">Draft - not sent</span> <span lang=\"ar\" dir=\"rtl\">")
                    .append("مسودة - لم ترسل</span></p>\n");
        }
        // English
        h.append("<section lang=\"en\" dir=\"ltr\" class=\"half\">\n<h1>").append(esc("Claim " + claim.number()))
                .append("</h1>\n<table class=\"facts\">\n");
        fact(h, "Merchant", claim.entityNameEn());
        fact(h, "Provider", claim.providerNameEn() + " (" + claim.providerCode() + ")");
        fact(h, "Period", Digits.date(claim.periodStart(), digits) + " - " + Digits.date(claim.periodEnd(), digits));
        fact(h, "Prepared on", Digits.date(claim.createdOn(), digits));
        if (claim.submittedOn() != null) {
            fact(h, "Sent on", Digits.date(claim.submittedOn(), digits));
        }
        if (claim.responseDueOn() != null) {
            fact(h, "Response due", Digits.date(claim.responseDueOn(), digits));
        }
        fact(h, "Shipments", Digits.count(lines.size(), digits));
        fact(h, "Total exposure", Digits.amount(exposure, cur, digits));
        fact(h, "Total claimed", Digits.amount(claimed, cur, digits));
        h.append("</table>\n");
        lines(h, lines, cur, digits, false);
        h.append("<p class=\"total\">").append(esc("Total claimed: ")).append(esc(Digits.amount(claimed, cur, digits)))
                .append("</p>\n<p class=\"terms\">")
                .append(esc("Please confirm receipt of this claim and send your decision per AWB (ACCEPTED, REJECTED "
                        + "or PARTIAL, with a reason code and the accepted amount)."))
                .append("</p>\n</section>\n");
        // Arabic
        h.append("<section lang=\"ar\" dir=\"rtl\" class=\"half\">\n<h1>").append("مطالبة رقم <bdi>")
                .append(esc(claim.number())).append("</bdi></h1>\n<table class=\"facts\">\n");
        fact(h, "التاجر", claim.entityNameAr());
        fact(h, "شركة الشحن", claim.providerNameAr() + " (" + claim.providerCode() + ")");
        fact(h, "الفترة", Digits.date(claim.periodStart(), digits) + " - " + Digits.date(claim.periodEnd(), digits));
        fact(h, "تاريخ الإعداد", Digits.date(claim.createdOn(), digits));
        if (claim.submittedOn() != null) {
            fact(h, "تاريخ الإرسال", Digits.date(claim.submittedOn(), digits));
        }
        if (claim.responseDueOn() != null) {
            fact(h, "موعد الرد", Digits.date(claim.responseDueOn(), digits));
        }
        fact(h, "عدد الشحنات", Digits.count(lines.size(), digits));
        fact(h, "إجمالي المبالغ محل النزاع", Digits.amount(exposure, cur, digits));
        fact(h, "إجمالي المطالبة", Digits.amount(claimed, cur, digits));
        h.append("</table>\n");
        lines(h, lines, cur, digits, true);
        h.append("<p class=\"total\">").append(esc("إجمالي المطالبة: ")).append(esc(Digits.amount(claimed, cur, digits)))
                .append("</p>\n<p class=\"terms\">")
                .append(esc("برجاء تأكيد استلام المطالبة وإرسال القرار لكل بوليصة (مقبول أو مرفوض أو جزئي، مع رمز "
                        + "السبب والمبلغ المقبول)."))
                .append("</p>\n</section>\n</main>\n</body>\n</html>\n");
        return h.toString();
    }

    private static void lines(StringBuilder h, List<Line> lines, String cur, EvidenceDigits digits, boolean arabic) {
        for (Line line : lines) {
            h.append("<article class=\"line\">\n<h2>");
            h.append(arabic ? "بند " : "Line ").append(esc(Digits.count(line.lineNo(), digits))).append(": <bdi>")
                    .append(esc(line.awb() != null ? line.awb() : line.evidenceKey())).append("</bdi> - ")
                    .append(esc(arabic ? typeAr(line.type()) : typeEn(line.type()))).append("</h2>\n<p>")
                    .append(esc(arabic ? summaryAr(line) : summaryEn(line))).append("</p>\n<table class=\"facts\">\n");
            fact(h, arabic ? "المبلغ محل النزاع" : "Exposure", Digits.amount(line.exposureMinor(), cur, digits));
            fact(h, arabic ? "المبلغ المطالب به" : "Claimed", Digits.amount(line.claimedMinor(), cur, digits));
            if (line.capped() && line.capMinor() != null) {
                fact(h, arabic ? "حد المسؤولية" : "Liability cap",
                        Digits.amount(line.capMinor(), cur, digits) + (arabic ? " حسب العقد" : " per contract"));
            }
            fact(h, arabic ? "قاعدة المسؤولية" : "Liability rule", line.ruleName());
            fact(h, arabic ? "تاريخ البداية" : "Trigger date", Digits.date(line.triggerDate(), digits));
            fact(h, arabic ? "آخر موعد للمطالبة" : "Claim deadline", Digits.date(line.deadlineDate(), digits)
                    + (arabic ? " (" + Digits.count(line.claimWindowBd(), digits) + " يوم عمل)"
                    : " (" + Digits.count(line.claimWindowBd(), digits) + " business days)"));
            fact(h, arabic ? "مفتاح الدليل" : "Evidence key", line.evidenceKey());
            h.append("</table>\n");
            for (Row row : line.rows()) {
                h.append("<table class=\"row\">\n<caption><bdi>").append(esc(row.source())).append("</bdi> <bdi>")
                        .append(esc(row.reference())).append("</bdi></caption>\n");
                for (Map.Entry<String, String> field : row.fields().entrySet()) {
                    h.append("<tr><th><bdi>").append(esc(field.getKey())).append("</bdi></th><td><bdi>")
                            .append(esc(fieldValue(field.getKey(), field.getValue(), digits))).append("</bdi></td></tr>\n");
                }
                h.append("</table>\n");
            }
            h.append("</article>\n");
        }
    }

    /** AWB and reference fields keep their characters; other field values follow the document's digits. */
    static String fieldValue(String name, String value, EvidenceDigits digits) {
        if (value == null) {
            return "";
        }
        String lower = name.toLowerCase(java.util.Locale.ROOT);
        if (lower.contains("awb") || lower.contains("reference") || lower.contains("ref") || lower.contains("order")
                || lower.contains("ticket") || lower.contains("key")) {
            return value;
        }
        return Digits.digits(value, digits);
    }

    private static void fact(StringBuilder h, String label, String value) {
        h.append("<tr><th>").append(esc(label)).append("</th><td>").append(esc(value == null ? "" : value))
                .append("</td></tr>\n");
    }

    static String summaryEn(Line line) {
        return line.summaryEn() != null && !line.summaryEn().isBlank() ? line.summaryEn()
                : defaultSummaryEn(line.type(), line.awb());
    }

    static String summaryAr(Line line) {
        return line.summaryAr() != null && !line.summaryAr().isBlank() ? line.summaryAr()
                : defaultSummaryAr(line.type(), line.awb());
    }

    /** The default English sentence per type when the producer sent none. */
    public static String defaultSummaryEn(ExceptionType type, String awb) {
        String subject = awb == null ? "" : " for " + awb;
        return switch (type) {
            case DELIVERED_NOT_REMITTED -> "Delivered but not remitted" + subject;
            case SHORT_COLLECTION -> "Collected COD below the expected COD" + subject;
            case FEE_OVERCHARGE -> "Fee charged above the contract rate" + subject;
            case STATUS_CONFLICT -> "Statement status disagrees with the courier feed" + subject;
            case DUPLICATE_CHARGE -> "Charged or credited twice" + subject;
            case WEIGHT_BAND_DISPUTE -> "Billed weight band above the declared band" + subject;
            case SHORT_REMITTANCE -> "Bank credit below the statement net";
            case STATEMENT_DOES_NOT_FOOT -> "Statement footer disagrees with its lines";
            case LOST_PARCEL -> "No courier status since pickup" + subject;
            case UNKNOWN_SHIPMENT -> "Statement line matches no shipment" + subject;
            case STATEMENT_GAP -> "Gap in bank statement balance continuity";
            case FEE_INVOICE_MISMATCH -> "Fee invoice differs from the statements";
            case GATEWAY_FEE_MISMATCH -> "Payout fee differs from the contract rate";
            case CHARGEBACK -> "Chargeback notice received";
        };
    }

    /** The default Arabic sentence per type. */
    public static String defaultSummaryAr(ExceptionType type, String awb) {
        String subject = awb == null ? "" : " للبوليصة " + awb;
        return switch (type) {
            case DELIVERED_NOT_REMITTED -> "تم التسليم ولم يتم التحويل" + subject;
            case SHORT_COLLECTION -> "مبلغ التحصيل أقل من المتوقع" + subject;
            case FEE_OVERCHARGE -> "رسوم أعلى من سعر العقد" + subject;
            case STATUS_CONFLICT -> "حالة الكشف تخالف حالة الشحنة" + subject;
            case DUPLICATE_CHARGE -> "رسوم أو تحصيل مكرر" + subject;
            case WEIGHT_BAND_DISPUTE -> "شريحة الوزن أعلى من الوزن المعلن" + subject;
            case SHORT_REMITTANCE -> "التحويل البنكي أقل من صافي الكشف";
            case STATEMENT_DOES_NOT_FOOT -> "إجماليات الكشف لا تطابق بنوده";
            case LOST_PARCEL -> "لا توجد حالة للشحنة منذ الاستلام" + subject;
            case UNKNOWN_SHIPMENT -> "بند في الكشف لا يطابق أي شحنة" + subject;
            case STATEMENT_GAP -> "فجوة في تسلسل أرصدة كشف البنك";
            case FEE_INVOICE_MISMATCH -> "فاتورة الرسوم تخالف الكشوف";
            case GATEWAY_FEE_MISMATCH -> "رسوم التحويل تخالف سعر العقد";
            case CHARGEBACK -> "إشعار استرداد مبلغ";
        };
    }

    static String typeEn(ExceptionType type) {
        String words = type.name().replace('_', ' ').toLowerCase(java.util.Locale.ROOT);
        return Character.toUpperCase(words.charAt(0)) + words.substring(1);
    }

    static String typeAr(ExceptionType type) {
        return switch (type) {
            case DELIVERED_NOT_REMITTED -> "تم التسليم ولم يحول";
            case SHORT_COLLECTION -> "نقص في التحصيل";
            case FEE_OVERCHARGE -> "رسوم زائدة";
            case STATUS_CONFLICT -> "تعارض في الحالة";
            case DUPLICATE_CHARGE -> "رسوم مكررة";
            case WEIGHT_BAND_DISPUTE -> "نزاع شريحة الوزن";
            case SHORT_REMITTANCE -> "نقص في التحويل";
            case STATEMENT_DOES_NOT_FOOT -> "كشف غير متوازن";
            case LOST_PARCEL -> "شحنة مفقودة";
            case UNKNOWN_SHIPMENT -> "شحنة غير معروفة";
            case STATEMENT_GAP -> "فجوة في كشف البنك";
            case FEE_INVOICE_MISMATCH -> "اختلاف فاتورة الرسوم";
            case GATEWAY_FEE_MISMATCH -> "اختلاف رسوم بوابة الدفع";
            case CHARGEBACK -> "استرداد مبلغ";
        };
    }

    /** HTML-escapes text (element content and attribute values). */
    static String esc(String value) {
        if (value == null) {
            return "";
        }
        StringBuilder out = new StringBuilder(value.length() + 16);
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '<' -> out.append("&lt;");
                case '>' -> out.append("&gt;");
                case '&' -> out.append("&amp;");
                case '"' -> out.append("&quot;");
                case '\'' -> out.append("&#39;");
                default -> out.append(c);
            }
        }
        return out.toString();
    }

    private static int scale(String currency) {
        try {
            return app.mizan.platform.money.Currencies.minorUnits(currency);
        } catch (RuntimeException e) {
            return 2;
        }
    }

    private static final String CSS = """
            @page { size: A4; margin: 14mm; }
            body { font-family: "Noto Sans", "Noto Naskh Arabic", Arial, sans-serif; font-size: 11pt; color: #111;
                   margin: 0; }
            .pack { max-width: 190mm; margin: 0 auto; }
            .draft { border: 2px dashed #b00; color: #b00; padding: 4px 8px; font-weight: bold; text-align: center; }
            .half { page-break-after: always; padding: 6mm 0; }
            .half:last-child { page-break-after: auto; }
            h1 { font-size: 16pt; margin: 0 0 4mm; }
            h2 { font-size: 12pt; margin: 4mm 0 2mm; }
            table { border-collapse: collapse; width: 100%; margin: 1mm 0 3mm; }
            th, td { border: 1px solid #999; padding: 2px 6px; text-align: start; vertical-align: top; }
            th { background: #f1f1f1; width: 35%; font-weight: 600; }
            caption { text-align: start; font-weight: 600; padding: 2px 0; }
            .line { page-break-inside: avoid; border-top: 1px solid #333; }
            .total { font-weight: bold; font-size: 12pt; }
            .terms { font-size: 9pt; color: #333; }
            @media print { .draft { color: #000; border-color: #000; } }
            """;
}
