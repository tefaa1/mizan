package app.mizan.intake.internal.read;

import app.mizan.intake.internal.template.FileFormat;
import app.mizan.intake.internal.template.TemplateDsl.CsvOptions;
import java.util.ArrayList;
import java.util.List;

/**
 * The scan (docs/spec/intake.md 8.3): sniffs the format from the bytes (never from the name or the declared type),
 * applies the hardening of every format and reads the file into a {@link RawBook}.
 *
 * <table>
 *   <tr><td>{@code PK\3\4} with {@code [Content_Types].xml} and {@code xl/workbook.xml}</td><td>XLSX</td></tr>
 *   <tr><td>a {@code vbaProject.bin} part</td><td>UNSAFE_CONTENT</td></tr>
 *   <tr><td>{@code D0 CF 11 E0} (legacy XLS, encrypted OOXML)</td><td>UNSUPPORTED_FORMAT</td></tr>
 *   <tr><td>text with the MT940 tags</td><td>MT940</td></tr>
 *   <tr><td>text without NUL in 8 KB, with a delimiter on line 1</td><td>CSV</td></tr>
 * </table>
 */
public final class RawFiles {

    /** 25 MB, the upload limit. */
    public static final long MAX_BYTES = 25L * 1024 * 1024;

    private RawFiles() {
    }

    /** The sniffed format; XLSX containers are inspected (zip limits, DOCTYPE, macros) on the way. */
    public static FileFormat sniff(byte[] bytes) {
        if (bytes.length == 0) {
            throw ReadFailure.unsupported("The file is empty");
        }
        if (bytes.length > MAX_BYTES) {
            throw ReadFailure.unsafe("The file is larger than 25 MB");
        }
        if (startsWith(bytes, 0x50, 0x4B, 0x03, 0x04)) {
            ZipGuard.Inspection inspection = ZipGuard.inspect(bytes);
            if (inspection.hasMacros()) {
                throw ReadFailure.unsafe("The workbook contains macros (vbaProject.bin)");
            }
            if (!inspection.isWorkbook()) {
                throw ReadFailure.unsupported("The zip file is not an Excel workbook (.xlsx)");
            }
            return FileFormat.XLSX;
        }
        if (startsWith(bytes, 0xD0, 0xCF, 0x11, 0xE0)) {
            throw ReadFailure.unsupported("Legacy .xls and password-protected workbooks are not supported; save as .xlsx");
        }
        if (startsWith(bytes, 0x25, 0x50, 0x44, 0x46)) {
            throw ReadFailure.unsupported("PDF statements are not supported");
        }
        if (!TextFiles.looksLikeText(bytes)) {
            throw ReadFailure.unsupported("The file is neither CSV, XLSX nor MT940");
        }
        String text = TextFiles.decode(bytes, null);
        if (Mt940.looksLike(text)) {
            return FileFormat.MT940;
        }
        if (Camt053.looksLike(text)) {
            return FileFormat.CAMT053;
        }
        if (CsvFiles.hasDelimiter(TextFiles.firstLine(text))) {
            return FileFormat.CSV;
        }
        throw ReadFailure.unsupported("The text file has no delimiter on its first line");
    }

    /** Reads the file in its sniffed format; CSV with {@code options} (null = AUTO, detected delimiter). */
    public static RawBook read(byte[] bytes, FileFormat format, CsvOptions options) {
        return switch (format) {
            case XLSX -> XlsxFiles.read(bytes);
            case CSV -> CsvFiles.read(bytes, options);
            case MT940 -> mt940(TextFiles.decode(bytes, null));
            case CAMT053 -> camt053(bytes);
        };
    }

    /** Sniffs and reads with default CSV options. */
    public static RawBook read(byte[] bytes) {
        return read(bytes, sniff(bytes), null);
    }

    private static RawBook camt053(byte[] bytes) {
        Mt940.Statement statement = Camt053.parse(bytes);
        RawSheet sheet = new RawSheet("", 1, false);
        return new RawBook(FileFormat.CAMT053, List.of(sheet), false, statement);
    }

    private static RawBook mt940(String text) {
        Mt940.Statement statement = Mt940.parse(text);
        RawSheet sheet = new RawSheet("", 1, false);
        int row = 0;
        for (String line : text.split("\r?\n")) {
            row++;
            if (row > TextFiles.MAX_ROWS) {
                throw ReadFailure.unsafe("More than " + TextFiles.MAX_ROWS + " lines");
            }
            if (line.length() > TextFiles.MAX_CELL_CHARS) {
                throw ReadFailure.unsafe("Line " + row + " is longer than 32 KB");
            }
            List<RawCell> cells = new ArrayList<>();
            if (!line.isBlank()) {
                cells.add(RawCell.text(0, line));
            }
            sheet.putRow(row, cells);
        }
        return new RawBook(FileFormat.MT940, List.of(sheet), false, statement);
    }

    private static boolean startsWith(byte[] bytes, int... prefix) {
        if (bytes.length < prefix.length) {
            return false;
        }
        for (int i = 0; i < prefix.length; i++) {
            if ((bytes[i] & 0xFF) != prefix[i]) {
                return false;
            }
        }
        return true;
    }
}
