package app.mizan.disputes.internal;

import static org.assertj.core.api.Assertions.assertThat;

import app.mizan.disputes.ExceptionType;
import app.mizan.disputes.web.EvidenceDigits;
import app.mizan.platform.text.CsvSafe;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** docs/spec/disputes.md 9.5 (EvidenceCsvTest and EvidencePackRendererTest of 15.2). */
class EvidencePackTest {

    static EvidencePack.Claim claim(boolean draft) {
        return new EvidencePack.Claim("CLM-2026-0001", draft, "Nawa Home", "نوا هوم", "SWIFT", "Swift Courier",
                "سويفت للشحن", "EGP", LocalDate.of(2026, 12, 2), draft ? null : LocalDate.of(2026, 12, 2),
                draft ? null : LocalDate.of(2026, 12, 16), LocalDate.of(2026, 10, 4), LocalDate.of(2026, 10, 7), 10,
                null);
    }

    static EvidencePack.Line line(int no, String awb, long exposure, long claimed, Map<String, String> fields) {
        return new EvidencePack.Line(no, awb, "DELIVERED_NOT_REMITTED:SWIFT:" + awb,
                ExceptionType.DELIVERED_NOT_REMITTED, "COD", null, LocalDate.of(2026, 10, 4),
                LocalDate.of(2026, 12, 29), exposure, claimed, claimed < exposure, claimed < exposure ? 200000L : null,
                "DECLARED_VALUE_CAPPED", 60, null, null,
                List.of(new EvidencePack.Row("COURIER_STATUS", awb, fields)));
    }

    static List<EvidencePack.Line> trio() {
        Map<String, String> plain = new LinkedHashMap<>();
        plain.put("AWB", "SW40319948");
        plain.put("Delivered on", "2026-10-04");
        Map<String, String> hostile = new LinkedHashMap<>();
        hostile.put("AWB", "SW40319970");
        hostile.put("Note", "=HYPERLINK(\"http://evil.example\",\"x\")");
        hostile.put("Customer", "+20 100 000 0000");
        hostile.put("City", "-cmd|' /C calc'!A0");
        hostile.put("Remark", "@SUM(1+1)");
        hostile.put("Tab", "\tTAB");
        hostile.put("Quoted", "a \"quoted\", value\r\nnext");
        hostile.put("Arabic", "القاهرة <script>alert(1)</script>");
        return List.of(line(1, "SW40319948", 90600, 90600, plain), line(2, "SW40319970", 77700, 77700, hostile),
                line(3, "SW40320058", 263200, 200000, Map.of("AWB", "SW40320058")));
    }

    static List<List<String>> renderedCells(String csv) {
        return CsvCells.split(csv);
    }

    @Test
    void everyCsvCellIsFormulaSafeEvenWithHostileFields() {
        String csv = new String(EvidencePack.csv(claim(false), trio()), StandardCharsets.UTF_8);
        assertThat(csv).startsWith(CsvSafe.BOM);
        List<List<String>> rows = renderedCells(csv.substring(1));
        assertThat(rows).hasSize(4);
        int width = rows.getFirst().size();
        for (List<String> row : rows) {
            assertThat(row).hasSize(width);
            for (String cell : row) {
                assertThat(CsvSafe.isFormulaSafe(cell, false)).as(cell).isTrue();
            }
        }
        assertThat(rows.getFirst()).startsWith("Claim", "Line", "AWB", "Exception type", "Claimed", "Currency",
                "Source", "Reference", "AWB", "Delivered on", "Note");
        assertThat(csv).contains("'=HYPERLINK").contains("'+20 100").contains("'-cmd").contains("'@SUM")
                .contains("القاهرة").contains("\"a \"\"quoted\"\", value\r\nnext\"");
        assertThat(rows.get(3)).contains("2000.00", "SW40320058");
    }

    @Test
    void theCsvIsByteIdenticalForTheSameInput() {
        assertThat(EvidencePack.csv(claim(false), trio())).isEqualTo(EvidencePack.csv(claim(false), trio()));
    }

    @Test
    void thePackIsBilingualAndEscapesHostileText() {
        String html = EvidencePack.html(claim(false), trio(), EvidenceDigits.LATIN);
        assertThat(html).contains("data-print-lang=\"bilingual\"").contains("<section lang=\"en\" dir=\"ltr\"")
                .contains("<section lang=\"ar\" dir=\"rtl\"").contains("CLM-2026-0001")
                .contains("2,000.00").contains("<bdi>SW40320058</bdi>")
                .doesNotContain("<script>").contains("&lt;script&gt;")
                .doesNotContain("Draft - not sent");
        assertThat(EvidencePack.html(claim(true), trio(), EvidenceDigits.LATIN)).contains("Draft - not sent");
        assertThat(html).isEqualTo(EvidencePack.html(claim(false), trio(), EvidenceDigits.LATIN));
    }

    @Test
    void arabicIndicDigitsNeverTouchAwbsOrKeys() {
        String html = EvidencePack.html(claim(false), trio(), EvidenceDigits.ARABIC_INDIC);
        assertThat(html).contains("data-digits=\"ARABIC_INDIC\"").contains("<bdi>SW40319948</bdi>")
                .contains("DELIVERED_NOT_REMITTED:SWIFT:SW40319948").contains("٢٬٠٠٠٫٠٠");
        assertThat(EvidencePack.fieldValue("AWB", "SW123", EvidenceDigits.ARABIC_INDIC)).isEqualTo("SW123");
        assertThat(EvidencePack.fieldValue("Delivered on", "2026-10-04", EvidenceDigits.ARABIC_INDIC))
                .isEqualTo("٢٠٢٦-١٠-٠٤");
    }
}
