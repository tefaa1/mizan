package app.mizan.platform.documents;

import app.mizan.platform.web.DomainException;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.http.InvalidMediaTypeException;
import org.springframework.http.MediaType;

/**
 * Checks a document's first bytes against its declared content type before it is stored (PRODUCT 8.9 "content sniffing
 * on uploads"): a "CSV" that is really a ZIP, a "PDF" that is an executable or an image that is text is refused with 415
 * {@code content_type_mismatch}; executables are refused whatever they claim to be. Downloads are served with
 * {@code X-Content-Type-Options: nosniff} as an attachment, so a stored file is never rendered as something else.
 */
final class ContentSniffer {

    /** What the bytes look like. */
    enum Kind {
        PDF, ZIP, OLE2, PNG, JPEG, GIF, WEBP, EXECUTABLE, TEXT, BINARY
    }

    /** Declared types that are text whatever their name (text/* is text too). */
    private static final Set<String> TEXT_TYPES = Set.of("application/json", "application/xml", "message/rfc822",
            "application/csv", "application/x-mt940", "application/ld+json");

    /** Declared types whose content is a ZIP container. */
    private static final Set<String> ZIP_TYPES = Set.of("application/zip", "application/x-zip-compressed",
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "application/vnd.openxmlformats-officedocument.presentationml.presentation");

    /** Declared types whose content is an OLE2 compound file (legacy Office). */
    private static final Set<String> OLE2_TYPES = Set.of("application/vnd.ms-excel", "application/msword",
            "application/vnd.ms-powerpoint");

    private static final Map<Kind, String> IMAGE_TYPES = Map.of(Kind.PNG, "image/png", Kind.JPEG, "image/jpeg",
            Kind.GIF, "image/gif", Kind.WEBP, "image/webp");

    private static final String OCTET_STREAM = "application/octet-stream";

    /** Bytes inspected for text: a NUL among them means binary. */
    private static final int TEXT_PROBE = 8192;

    private ContentSniffer() {
    }

    /**
     * Verifies the content against the declared type and returns the type to store (normalized: lower-case, without
     * parameters other than {@code charset}).
     *
     * @throws DomainException 415 {@code unsupported_content_type} for a malformed or empty type, 415
     *                         {@code content_type_mismatch} when the bytes are something else
     */
    static String verify(String declaredType, String fileName, byte[] content) {
        MediaType declared;
        try {
            declared = MediaType.parseMediaType(declaredType == null ? "" : declaredType.strip());
        } catch (InvalidMediaTypeException e) {
            throw unsupported(declaredType);
        }
        if (declared.isWildcardType() || declared.isWildcardSubtype()) {
            throw unsupported(declaredType);
        }
        String base = (declared.getType() + "/" + declared.getSubtype()).toLowerCase(Locale.ROOT);
        String normalized = declared.getCharset() == null ? base : base + ";charset=" + declared.getCharset().name();
        Kind actual = sniff(content);
        if (actual == Kind.EXECUTABLE) {
            throw mismatch(base, "an executable program");
        }
        boolean ok = switch (actual) {
            case PDF -> base.equals("application/pdf") || base.equals(OCTET_STREAM);
            case ZIP -> ZIP_TYPES.contains(base) || base.equals(OCTET_STREAM);
            case OLE2 -> OLE2_TYPES.contains(base) || base.equals(OCTET_STREAM);
            case PNG, JPEG, GIF, WEBP -> base.equals(IMAGE_TYPES.get(actual)) || base.equals(OCTET_STREAM);
            // Browsers on Windows with Excel installed declare .csv files as application/vnd.ms-excel
            case TEXT -> isText(base) || base.equals(OCTET_STREAM)
                    || (base.equals("application/vnd.ms-excel") && hasExtension(fileName, ".csv"));
            case BINARY -> base.equals(OCTET_STREAM);
            case EXECUTABLE -> false;
        };
        if (!ok) {
            throw mismatch(base, describe(actual));
        }
        if (actual == Kind.TEXT && base.equals("application/vnd.ms-excel")) {
            return "text/csv";
        }
        return normalized;
    }

    static Kind sniff(byte[] content) {
        if (startsWith(content, 0x25, 0x50, 0x44, 0x46, 0x2D)) { // %PDF-
            return Kind.PDF;
        }
        if (startsWith(content, 0x50, 0x4B, 0x03, 0x04) || startsWith(content, 0x50, 0x4B, 0x05, 0x06)) { // PK
            return Kind.ZIP;
        }
        if (startsWith(content, 0xD0, 0xCF, 0x11, 0xE0, 0xA1, 0xB1, 0x1A, 0xE1)) {
            return Kind.OLE2;
        }
        if (startsWith(content, 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)) {
            return Kind.PNG;
        }
        if (startsWith(content, 0xFF, 0xD8, 0xFF)) {
            return Kind.JPEG;
        }
        if (startsWith(content, 0x47, 0x49, 0x46, 0x38)) { // GIF8
            return Kind.GIF;
        }
        if (startsWith(content, 0x52, 0x49, 0x46, 0x46) && content.length >= 12 && content[8] == 'W'
                && content[9] == 'E' && content[10] == 'B' && content[11] == 'P') {
            return Kind.WEBP;
        }
        if ((startsWith(content, 0x4D, 0x5A) && hasNul(content, 64)) // MZ header of a Windows PE (binary, not "MZ..." text)
                || startsWith(content, 0x7F, 0x45, 0x4C, 0x46) // ELF
                || startsWith(content, 0xCF, 0xFA, 0xED, 0xFE) || startsWith(content, 0xFE, 0xED, 0xFA, 0xCF) // Mach-O
                || startsWith(content, 0xCA, 0xFE, 0xBA, 0xBE)) { // Mach-O fat binary, Java class
            return Kind.EXECUTABLE;
        }
        if (startsWith(content, 0xFF, 0xFE) || startsWith(content, 0xFE, 0xFF)) {
            return Kind.TEXT; // UTF-16 with a byte order mark (Excel's "Unicode text" export): NULs are expected
        }
        return hasNul(content, TEXT_PROBE) ? Kind.BINARY : Kind.TEXT;
    }

    private static boolean hasNul(byte[] content, int within) {
        int probe = Math.min(content.length, within);
        for (int i = 0; i < probe; i++) {
            if (content[i] == 0) {
                return true;
            }
        }
        return false;
    }

    private static boolean isText(String base) {
        return base.startsWith("text/") || TEXT_TYPES.contains(base) || base.endsWith("+json") || base.endsWith("+xml");
    }

    private static boolean hasExtension(String fileName, String extension) {
        return fileName != null && fileName.toLowerCase(Locale.ROOT).endsWith(extension);
    }

    private static boolean startsWith(byte[] content, int... magic) {
        if (content.length < magic.length) {
            return false;
        }
        for (int i = 0; i < magic.length; i++) {
            if ((content[i] & 0xFF) != magic[i]) {
                return false;
            }
        }
        return true;
    }

    private static String describe(Kind kind) {
        return switch (kind) {
            case PDF -> "a PDF document";
            case ZIP -> "a ZIP container (e.g. an XLSX workbook)";
            case OLE2 -> "a legacy Office file (e.g. XLS)";
            case PNG, JPEG, GIF, WEBP -> "an image (" + IMAGE_TYPES.get(kind) + ")";
            case EXECUTABLE -> "an executable program";
            case TEXT -> "plain text";
            case BINARY -> "binary data of an unknown format";
        };
    }

    private static DomainException unsupported(String declaredType) {
        return new DomainException("unsupported_content_type", "The file's content type '" + declaredType
                + "' is not a valid media type.", HttpStatus.UNSUPPORTED_MEDIA_TYPE);
    }

    private static DomainException mismatch(String declared, String actual) {
        return new DomainException("content_type_mismatch", "The file says it is " + declared + " but its content is "
                + actual + ".", HttpStatus.UNSUPPORTED_MEDIA_TYPE, Map.of("declaredType", declared));
    }
}
