package app.mizan.intake.internal.read;

import app.mizan.intake.internal.template.TemplateDsl.CsvOptions.Encoding;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;

/** Decoding of text files (CSV, MT940): a UTF-8 BOM or valid UTF-8 means UTF-8, anything else Windows-1256. */
public final class TextFiles {

    public static final Charset WINDOWS_1256 = Charset.forName("windows-1256");

    /** Caps on every format (docs/spec/intake.md 8.3); past them the file is UNSAFE_CONTENT. */
    public static final int MAX_ROWS = 200_000;
    public static final int MAX_COLUMNS = 200;
    public static final int MAX_CELL_CHARS = 32 * 1024;

    private TextFiles() {
    }

    /** True when the first 8 KB hold no NUL byte. */
    public static boolean looksLikeText(byte[] bytes) {
        int probe = Math.min(bytes.length, 8192);
        for (int i = 0; i < probe; i++) {
            if (bytes[i] == 0) {
                return false;
            }
        }
        return true;
    }

    public static boolean hasUtf8Bom(byte[] bytes) {
        return bytes.length >= 3 && (bytes[0] & 0xFF) == 0xEF && (bytes[1] & 0xFF) == 0xBB && (bytes[2] & 0xFF) == 0xBF;
    }

    /** Decodes with the requested encoding; AUTO: UTF-8 when the bytes are valid UTF-8, else Windows-1256. */
    public static String decode(byte[] bytes, Encoding encoding) {
        Encoding wanted = encoding == null ? Encoding.AUTO : encoding;
        if (hasUtf8Bom(bytes)) {
            return new String(bytes, 3, bytes.length - 3, StandardCharsets.UTF_8);
        }
        return switch (wanted) {
            case UTF_8 -> new String(bytes, StandardCharsets.UTF_8);
            case WINDOWS_1256 -> new String(bytes, WINDOWS_1256);
            case AUTO -> {
                try {
                    yield StandardCharsets.UTF_8.newDecoder()
                            .onMalformedInput(CodingErrorAction.REPORT)
                            .onUnmappableCharacter(CodingErrorAction.REPORT)
                            .decode(ByteBuffer.wrap(bytes))
                            .toString();
                } catch (CharacterCodingException e) {
                    yield new String(bytes, WINDOWS_1256);
                }
            }
        };
    }

    /** The first line of a text (without its terminator). */
    public static String firstLine(String text) {
        int end = text.indexOf('\n');
        String line = end < 0 ? text : text.substring(0, end);
        return line.endsWith("\r") ? line.substring(0, line.length() - 1) : line;
    }
}
