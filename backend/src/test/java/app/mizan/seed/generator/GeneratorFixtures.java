package app.mizan.seed.generator;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVRecord;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

/** Shared generated worlds (generated once per configuration) and independent parsers of the rendered files. */
final class GeneratorFixtures {

    record Rendered(GeneratedWorld world, Map<String, byte[]> files) {
    }

    private static final Map<Boolean, Rendered> CACHE = new HashMap<>();

    private GeneratorFixtures() {
    }

    static synchronized Rendered get(boolean heldOut) {
        return CACHE.computeIfAbsent(heldOut, h -> {
            GeneratedWorld w = WorldGenerator.generate(h ? GeneratorConfig.heldOutDefaults() : GeneratorConfig.defaults());
            return new Rendered(w, WorldFiles.render(w));
        });
    }

    // ---------------------------------------------------------------- parsed statements

    record Line(String awb, String orderRef, String carrier, String status, long codMinor, Map<String, Long> fees,
                long vatMinor, long netMinor) {
        long feesMinor() {
            return fees.values().stream().mapToLong(Long::longValue).sum();
        }
    }

    record Footer(int count, long codMinor, long feesMinor, long vatMinor, long netMinor) {
    }

    record Parsed(String ref, List<Line> lines, Footer footer) {
        long sumCod() {
            return lines.stream().mapToLong(Line::codMinor).sum();
        }

        long sumFees() {
            return lines.stream().mapToLong(Line::feesMinor).sum();
        }

        long sumVat() {
            return lines.stream().mapToLong(Line::vatMinor).sum();
        }

        long sumNet() {
            return lines.stream().mapToLong(Line::netMinor).sum();
        }
    }

    static long minor(String decimal) {
        return new BigDecimal(decimal.strip()).movePointRight(2).longValueExact();
    }

    static long minor(double value) {
        return BigDecimal.valueOf(value).setScale(2, RoundingMode.HALF_UP).movePointRight(2).longValueExact();
    }

    static List<CSVRecord> csv(byte[] bytes) {
        try {
            return CSVFormat.RFC4180.parse(new InputStreamReader(new ByteArrayInputStream(bytes),
                    StandardCharsets.UTF_8)).getRecords();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static XSSFWorkbook xlsx(byte[] bytes) {
        try {
            return new XSSFWorkbook(new ByteArrayInputStream(bytes));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static String text(Row row, int col) {
        if (row == null) {
            return "";
        }
        Cell c = row.getCell(col);
        if (c == null) {
            return "";
        }
        return c.getCellType() == CellType.STRING ? c.getStringCellValue() : c.toString();
    }

    static double number(Row row, int col) {
        return row.getCell(col).getNumericCellValue();
    }

    static Parsed parse(String layout, byte[] bytes) {
        return switch (layout) {
            case "SWIFT_CSV" -> swift(bytes);
            case "NILE_XLSX_V1" -> nileV1(bytes);
            case "NILE_XLSX_V2" -> nileV2(bytes);
            case "SHIPHUB_XLSX" -> shipHub(bytes);
            default -> throw new IllegalArgumentException(layout);
        };
    }

    static Parsed swift(byte[] bytes) {
        List<CSVRecord> rows = csv(bytes);
        List<Line> lines = new ArrayList<>();
        Footer footer = null;
        String ref = null;
        for (CSVRecord r : rows.subList(1, rows.size())) {
            if (r.get(0).equals("TOTAL")) {
                long fees = minor(r.get(9)) + minor(r.get(10)) + minor(r.get(11)) + minor(r.get(12));
                footer = new Footer(Integer.parseInt(r.get(2)), minor(r.get(8)), fees, minor(r.get(13)),
                        minor(r.get(14)));
                continue;
            }
            ref = r.get(0);
            Map<String, Long> fees = new LinkedHashMap<>();
            fees.put("DELIVERY", minor(r.get(9)));
            fees.put("COD_COLLECTION", minor(r.get(10)));
            fees.put("RETURN", minor(r.get(11)));
            fees.put("REFUSAL", minor(r.get(12)));
            lines.add(new Line(r.get(2), r.get(3), "SWIFT", r.get(5), minor(r.get(8)), fees, minor(r.get(13)),
                    minor(r.get(14))));
        }
        return new Parsed(ref, lines, footer);
    }

    static Parsed nileV1(byte[] bytes) {
        try (XSSFWorkbook wb = xlsx(bytes)) {
            Sheet sh = wb.getSheet(StatementWriters.NILE_V1_SHEET);
            List<Line> lines = new ArrayList<>();
            int r = 1;
            for (; sh.getRow(r) != null && !text(sh.getRow(r), 0).isEmpty(); r++) {
                Row row = sh.getRow(r);
                Map<String, Long> fees = new LinkedHashMap<>();
                fees.put("DELIVERY", minor(number(row, 5)));
                fees.put("COD_COLLECTION", minor(number(row, 6)));
                fees.put("RETURN", minor(number(row, 7)));
                fees.put("REFUSAL", minor(number(row, 8)));
                lines.add(new Line(text(row, 0), text(row, 1), "NILE", text(row, 3), minor(number(row, 4)), fees,
                        minor(number(row, 9)), minor(number(row, 10))));
            }
            int s = r + 1; // one empty row, then the summary block
            Map<String, Row> summary = new LinkedHashMap<>();
            for (int i = 0; i < 8; i++) {
                summary.put(text(sh.getRow(s + i), 0), sh.getRow(s + i));
            }
            List<String> labels = StatementWriters.NILE_SUMMARY_LABELS_V1;
            Footer footer = new Footer((int) number(summary.get(labels.get(3)), 1),
                    minor(number(summary.get(labels.get(4)), 1)), minor(number(summary.get(labels.get(5)), 1)),
                    minor(number(summary.get(labels.get(6)), 1)), minor(number(summary.get(labels.get(7)), 1)));
            return new Parsed(text(summary.get(labels.get(0)), 1), lines, footer);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static Parsed nileV2(byte[] bytes) {
        try (XSSFWorkbook wb = xlsx(bytes)) {
            Sheet sh = wb.getSheet(StatementWriters.NILE_V2_DATA_SHEET);
            List<Line> lines = new ArrayList<>();
            for (int r = 2; sh.getRow(r) != null; r++) {
                Row row = sh.getRow(r);
                Map<String, Long> fees = new LinkedHashMap<>();
                fees.put("DELIVERY", Amounts.parseArabicIndic(text(row, 6)));
                fees.put("COD_COLLECTION", Amounts.parseArabicIndic(text(row, 7)));
                fees.put("RETURN", Amounts.parseArabicIndic(text(row, 8)));
                fees.put("REFUSAL", Amounts.parseArabicIndic(text(row, 9)));
                lines.add(new Line(text(row, 1), text(row, 2), "NILE", text(row, 4),
                        Amounts.parseArabicIndic(text(row, 5)), fees, Amounts.parseArabicIndic(text(row, 10)),
                        Amounts.parseArabicIndic(text(row, 11))));
            }
            Sheet sum = wb.getSheet(StatementWriters.NILE_V2_SUMMARY_SHEET);
            Footer footer = new Footer((int) Amounts.parseArabicIndic(text(sum.getRow(3), 1)) / 100,
                    Amounts.parseArabicIndic(text(sum.getRow(4), 1)), Amounts.parseArabicIndic(text(sum.getRow(5), 1)),
                    Amounts.parseArabicIndic(text(sum.getRow(6), 1)), Amounts.parseArabicIndic(text(sum.getRow(7), 1)));
            return new Parsed(text(sum.getRow(0), 1), lines, footer);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static Parsed shipHub(byte[] bytes) {
        try (XSSFWorkbook wb = xlsx(bytes)) {
            Sheet sh = wb.getSheet(StatementWriters.SHIPHUB_SHEET);
            List<Line> lines = new ArrayList<>();
            Footer footer = null;
            for (int r = StatementWriters.SHIPHUB_HEADER_ROW; sh.getRow(r) != null; r++) {
                Row row = sh.getRow(r);
                if (text(row, 0).equals("TOTAL")) {
                    long fees = 0;
                    for (int c = 8; c <= 12; c++) {
                        fees += minor(number(row, c));
                    }
                    footer = new Footer((int) number(row, 1), minor(number(row, 7)), fees, minor(number(row, 13)),
                            minor(number(row, 14)));
                    break;
                }
                Map<String, Long> fees = new LinkedHashMap<>();
                fees.put("DELIVERY", minor(number(row, 8)));
                fees.put("COD_COLLECTION", minor(number(row, 9)));
                fees.put("RETURN", minor(number(row, 10)));
                fees.put("REFUSAL", minor(number(row, 11)));
                fees.put("OTHER", minor(number(row, 12)));
                lines.add(new Line(text(row, 0), text(row, 2), text(row, 1), text(row, 4), minor(number(row, 7)),
                        fees, minor(number(row, 13)), minor(number(row, 14))));
            }
            return new Parsed(text(sh.getRow(1), 1), lines, footer);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
