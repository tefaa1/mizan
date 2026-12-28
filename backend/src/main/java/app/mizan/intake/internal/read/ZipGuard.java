package app.mizan.intake.internal.read;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Inspects an OOXML container before POI opens it (docs/spec/intake.md 8.3): at most 1,000 entries, at most 100 MB per
 * entry and 200 MB in all when inflated, an inflate ratio of at least 0.01 per entry (zip bombs), no macro project
 * ({@code vbaProject.bin}), no {@code <!DOCTYPE} in any XML part (XXE), and the workbook parts present. Nothing is
 * kept in memory beyond a small window for the DOCTYPE search.
 */
public final class ZipGuard {

    public static final int MAX_ENTRIES = 1_000;
    public static final long MAX_ENTRY_BYTES = 100L * 1024 * 1024;
    public static final long MAX_TOTAL_BYTES = 200L * 1024 * 1024;
    public static final double MIN_INFLATE_RATIO = 0.01;
    /** Entries smaller than this are not ratio-checked (tiny parts compress very well). */
    static final long RATIO_GRACE_BYTES = 1024 * 1024;

    private static final byte[] DOCTYPE = "<!doctype".getBytes(StandardCharsets.US_ASCII);

    private ZipGuard() {
    }

    /** What the container holds. */
    public record Inspection(boolean hasContentTypes, boolean hasWorkbook, boolean hasMacros) {

        public boolean isWorkbook() {
            return hasContentTypes && hasWorkbook;
        }
    }

    /**
     * Walks every entry.
     *
     * @throws ReadFailure UNSAFE_CONTENT past a limit or for a DOCTYPE; UNSUPPORTED_FORMAT for a corrupt container
     */
    public static Inspection inspect(byte[] bytes) {
        boolean contentTypes = false;
        boolean workbook = false;
        boolean macros = false;
        long total = 0;
        int entries = 0;
        byte[] buffer = new byte[16 * 1024];
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                entries++;
                if (entries > MAX_ENTRIES) {
                    throw ReadFailure.unsafe("The workbook has more than " + MAX_ENTRIES + " parts");
                }
                String name = entry.getName();
                String lower = name.toLowerCase(Locale.ROOT);
                if (name.equals("[Content_Types].xml")) {
                    contentTypes = true;
                }
                if (lower.equals("xl/workbook.xml")) {
                    workbook = true;
                }
                if (lower.endsWith("vbaproject.bin")) {
                    macros = true;
                }
                boolean xml = lower.endsWith(".xml") || lower.endsWith(".rels") || lower.endsWith(".vml");
                long size = 0;
                int matched = 0;
                int read;
                while ((read = zip.read(buffer)) > 0) {
                    size += read;
                    total += read;
                    if (size > MAX_ENTRY_BYTES) {
                        throw ReadFailure.unsafe("Part " + name + " inflates to more than 100 MB");
                    }
                    if (total > MAX_TOTAL_BYTES) {
                        throw ReadFailure.unsafe("The workbook inflates to more than 200 MB");
                    }
                    if (xml) {
                        for (int i = 0; i < read; i++) {
                            byte b = buffer[i];
                            byte lowerByte = (byte) (b >= 'A' && b <= 'Z' ? b + 32 : b);
                            if (lowerByte == DOCTYPE[matched]) {
                                matched++;
                                if (matched == DOCTYPE.length) {
                                    throw ReadFailure.unsafe("Part " + name + " declares a DOCTYPE");
                                }
                            } else {
                                matched = lowerByte == DOCTYPE[0] ? 1 : 0;
                            }
                        }
                    }
                }
                long compressed = entry.getCompressedSize();
                if (size > RATIO_GRACE_BYTES && compressed > 0 && (double) compressed / size < MIN_INFLATE_RATIO) {
                    throw ReadFailure.unsafe("Part " + name + " inflates " + (size / Math.max(compressed, 1))
                            + " times (zip bomb)");
                }
                zip.closeEntry();
            }
        } catch (IOException | IllegalArgumentException e) {
            throw new ReadFailure(app.mizan.intake.internal.RejectReason.UNSUPPORTED_FORMAT,
                    "The workbook container cannot be read: " + e.getMessage(), e);
        }
        if (entries == 0) {
            throw ReadFailure.unsupported("The file is an empty zip container");
        }
        return new Inspection(contentTypes, workbook, macros);
    }

    static InputStream stream(byte[] bytes) {
        return new ByteArrayInputStream(bytes);
    }
}
