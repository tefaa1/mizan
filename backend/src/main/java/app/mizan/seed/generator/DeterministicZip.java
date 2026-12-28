package app.mizan.seed.generator;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.LocalDateTime;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * Re-packs an OOXML zip so its bytes depend only on its content: same entry order, every entry stamped with one fixed
 * local time (no extended-timestamp fields), DEFLATE at the default level. POI otherwise stamps entries with the
 * current time, and XMLBeans ends the XML declaration with the platform's line separator: it is always CRLF here, so a
 * file has the same SHA-256 on Windows, on Linux and in the container (fixture keys, the hosted allowlist and the locks of
 * {@code eval/} depend on it).
 */
final class DeterministicZip {

    /** Entry time of every generated XLSX part (wall clock, no zone: DOS time). */
    static final LocalDateTime ENTRY_TIME = LocalDateTime.of(2026, 12, 1, 0, 0, 0);

    private DeterministicZip() {
    }

    static byte[] normalize(byte[] zip) {
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zip))) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream(zip.length + 1024);
            try (ZipOutputStream out = new ZipOutputStream(bytes)) {
                out.setLevel(java.util.zip.Deflater.DEFAULT_COMPRESSION);
                ZipEntry e;
                while ((e = in.getNextEntry()) != null) {
                    ZipEntry copy = new ZipEntry(e.getName());
                    copy.setTimeLocal(ENTRY_TIME);
                    copy.setMethod(ZipEntry.DEFLATED);
                    out.putNextEntry(copy);
                    out.write(declarationWithCrLf(in.readAllBytes()));
                    out.closeEntry();
                }
            }
            return bytes.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static byte[] declarationWithCrLf(byte[] part) {
        if (part.length < 5 || part[0] != '<' || part[1] != '?' || part[2] != 'x' || part[3] != 'm' || part[4] != 'l') {
            return part;
        }
        int end = 5;
        while (end < part.length && part[end - 1] != '>') {
            end++;
        }
        if (end == part.length || part[end] != '\n') {
            return part;
        }
        byte[] out = new byte[part.length + 1];
        System.arraycopy(part, 0, out, 0, end);
        out[end] = '\r';
        System.arraycopy(part, end, out, end + 1, part.length - end);
        return out;
    }
}
