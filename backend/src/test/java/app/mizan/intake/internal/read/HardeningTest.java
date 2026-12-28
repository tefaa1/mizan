package app.mizan.intake.internal.read;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import app.mizan.intake.internal.RejectReason;
import app.mizan.intake.internal.parse.GoldenFiles;
import app.mizan.intake.internal.template.FileFormat;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;

/** The scan's hardening (docs/spec/intake.md 8.3): zip bombs, DOCTYPE, macros, legacy and foreign formats, caps. */
public class HardeningTest {

    static final String CONTENT_TYPES = "<?xml version=\"1.0\"?><Types xmlns=\"http://schemas.openxmlformats.org/package/"
            + "2006/content-types\"></Types>";
    static final String WORKBOOK = "<?xml version=\"1.0\"?><workbook xmlns=\"http://schemas.openxmlformats.org/"
            + "spreadsheetml/2006/main\"><sheets/></workbook>";

    static byte[] zip(Map<String, byte[]> entries) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue());
                zip.closeEntry();
            }
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        return out.toByteArray();
    }

    /** A workbook-shaped zip with a 60 MB part of zeros (compresses about 1000:1). */
    public static byte[] zipBomb() {
        return zip(new java.util.LinkedHashMap<>(Map.of("[Content_Types].xml", CONTENT_TYPES.getBytes(StandardCharsets.UTF_8),
                "xl/workbook.xml", WORKBOOK.getBytes(StandardCharsets.UTF_8),
                "xl/worksheets/sheet1.xml", new byte[60 * 1024 * 1024])));
    }

    /** A workbook-shaped zip whose workbook part declares an external entity. */
    public static byte[] xxe() {
        String evil = "<?xml version=\"1.0\"?><!DOCTYPE workbook [<!ENTITY xxe SYSTEM \"file:///etc/passwd\">]>"
                + "<workbook xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\"><sheets/>&xxe;"
                + "</workbook>";
        return zip(new java.util.LinkedHashMap<>(Map.of("[Content_Types].xml", CONTENT_TYPES.getBytes(StandardCharsets.UTF_8),
                "xl/workbook.xml", evil.getBytes(StandardCharsets.UTF_8))));
    }

    public static byte[] macroWorkbook() {
        return zip(new java.util.LinkedHashMap<>(Map.of("[Content_Types].xml", CONTENT_TYPES.getBytes(StandardCharsets.UTF_8),
                "xl/workbook.xml", WORKBOOK.getBytes(StandardCharsets.UTF_8), "xl/vbaProject.bin", new byte[] {1, 2, 3})));
    }

    @Test
    void aZipBombIsUnsafe() {
        assertThatThrownBy(() -> RawFiles.sniff(zipBomb())).isInstanceOf(ReadFailure.class)
                .extracting(e -> ((ReadFailure) e).reason()).isEqualTo(RejectReason.UNSAFE_CONTENT);
    }

    @Test
    void aDoctypeIsUnsafe() {
        assertThatThrownBy(() -> RawFiles.sniff(xxe())).isInstanceOf(ReadFailure.class)
                .extracting(e -> ((ReadFailure) e).reason()).isEqualTo(RejectReason.UNSAFE_CONTENT);
    }

    @Test
    void aMacroWorkbookIsUnsafe() {
        assertThatThrownBy(() -> RawFiles.sniff(macroWorkbook())).isInstanceOf(ReadFailure.class)
                .extracting(e -> ((ReadFailure) e).reason()).isEqualTo(RejectReason.UNSAFE_CONTENT);
    }

    @Test
    void legacyXlsPdfAndBinaryAreUnsupported() {
        byte[] xls = {(byte) 0xD0, (byte) 0xCF, 0x11, (byte) 0xE0, (byte) 0xA1, (byte) 0xB1, 0x1A, (byte) 0xE1};
        byte[] pdf = "%PDF-1.7\n".getBytes(StandardCharsets.US_ASCII);
        byte[] binary = {0, 1, 2, 3, 0, 0, 7};
        for (byte[] bytes : new byte[][] {xls, pdf, binary, new byte[0]}) {
            assertThatThrownBy(() -> RawFiles.sniff(bytes)).isInstanceOf(ReadFailure.class)
                    .extracting(e -> ((ReadFailure) e).reason()).isEqualTo(RejectReason.UNSUPPORTED_FORMAT);
        }
    }

    @Test
    void anOversizedFileIsUnsafe() {
        byte[] big = new byte[(int) RawFiles.MAX_BYTES + 1];
        assertThatThrownBy(() -> RawFiles.sniff(big)).isInstanceOf(ReadFailure.class)
                .extracting(e -> ((ReadFailure) e).reason()).isEqualTo(RejectReason.UNSAFE_CONTENT);
    }

    @Test
    void tooManyColumnsIsUnsafe() {
        String line = "a,".repeat(TextFiles.MAX_COLUMNS + 5) + "a\n";
        byte[] csv = (line + line).getBytes(StandardCharsets.UTF_8);
        assertThatThrownBy(() -> RawFiles.read(csv)).isInstanceOf(ReadFailure.class)
                .extracting(e -> ((ReadFailure) e).reason()).isEqualTo(RejectReason.UNSAFE_CONTENT);
    }

    @Test
    void theGeneratorFilesSniffToTheirFormats() {
        assertThat(RawFiles.sniff(GoldenFiles.file("swift-statement-2026-10.csv"))).isEqualTo(FileFormat.CSV);
        assertThat(RawFiles.sniff(GoldenFiles.file("nile-statement-2026-11-26.xlsx"))).isEqualTo(FileFormat.XLSX);
        assertThat(RawFiles.sniff(GoldenFiles.file("dtb-statement-2026-11.mt940"))).isEqualTo(FileFormat.MT940);
    }

    @Test
    void aCsvWithBomAndWindows1256Reads() {
        byte[] utf8 = "﻿الرقم,المبلغ\n1,10.50\n".getBytes(StandardCharsets.UTF_8);
        RawBook book = RawFiles.read(utf8);
        assertThat(book.firstVisible().text(1, 0)).isEqualTo("الرقم");
        byte[] cp1256 = "الرقم,المبلغ\n1,10.50\n".getBytes(java.nio.charset.Charset.forName("windows-1256"));
        assertThat(RawFiles.read(cp1256).firstVisible().text(1, 1)).isEqualTo("المبلغ");
    }
}
