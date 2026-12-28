package app.mizan.tax.internal;

import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.ByteBuffer;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/**
 * ZATCA QR payload: Base64 (RFC 4648, padding optional) of TLV records (1-byte tag, 1-byte length, value) to the end
 * (r2c 7.2 check 13). Tags 1-5 are UTF-8 text (seller name, seller VAT, timestamp, total with VAT, VAT) and must each
 * appear once; tags 6-9 (Phase 2 hash, signature, key, stamp) are binary and only recorded as present.
 */
public final class QrTlv {

    static final ZoneId RIYADH = ZoneId.of("Asia/Riyadh");

    /** Decoded text of tags 1-5 and every tag present. */
    public record Decoded(Map<Integer, String> text, List<Integer> presentTags) {

        public String tag(int tag) {
            return text.get(tag);
        }

        /** The date of tag 3 in Asia/Riyadh (a timestamp without offset is taken as Riyadh time). */
        public Optional<LocalDate> date() {
            String t = tag(3);
            if (t == null) {
                return Optional.empty();
            }
            try {
                return Optional.of(Instant.from(OffsetDateTime.parse(t)).atZone(RIYADH).toLocalDate());
            } catch (RuntimeException e) {
                try {
                    return Optional.of(LocalDateTime.parse(t).toLocalDate());
                } catch (RuntimeException e2) {
                    try {
                        return Optional.of(LocalDate.parse(t.length() >= 10 ? t.substring(0, 10) : t));
                    } catch (RuntimeException e3) {
                        return Optional.empty();
                    }
                }
            }
        }
    }

    private QrTlv() {
    }

    /** Decodes the text, or empty when it is not Base64 TLV with tags 1-5 present once each. */
    public static Optional<Decoded> decode(String base64) {
        if (base64 == null) {
            return Optional.empty();
        }
        byte[] bytes;
        try {
            String clean = base64.strip().replaceAll("\\s", "");
            int pad = (4 - clean.length() % 4) % 4;
            if (pad == 3) {
                return Optional.empty();
            }
            bytes = Base64.getDecoder().decode(clean + "=".repeat(pad));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
        Map<Integer, String> text = new TreeMap<>();
        List<Integer> present = new ArrayList<>();
        int i = 0;
        while (i < bytes.length) {
            if (i + 2 > bytes.length) {
                return Optional.empty();
            }
            int tag = bytes[i] & 0xFF;
            int len = bytes[i + 1] & 0xFF;
            if (i + 2 + len > bytes.length) {
                return Optional.empty();
            }
            if (tag >= 1 && tag <= 5) {
                if (text.containsKey(tag)) {
                    return Optional.empty();
                }
                try {
                    text.put(tag, StandardCharsets.UTF_8.newDecoder()
                            .onMalformedInput(CodingErrorAction.REPORT)
                            .decode(ByteBuffer.wrap(bytes, i + 2, len)).toString());
                } catch (CharacterCodingException e) {
                    return Optional.empty();
                }
            }
            if (!present.contains(tag)) {
                present.add(tag);
            }
            i += 2 + len;
        }
        for (int t = 1; t <= 5; t++) {
            if (!text.containsKey(t)) {
                return Optional.empty();
            }
        }
        return Optional.of(new Decoded(text, present));
    }

    /** Encodes tags 1-5 (tests and the generator's twin). */
    public static String encode(String sellerName, String vat, String timestamp, String total, String vatAmount) {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        String[] values = {sellerName, vat, timestamp, total, vatAmount};
        for (int t = 0; t < values.length; t++) {
            byte[] v = values[t].getBytes(StandardCharsets.UTF_8);
            out.write(t + 1);
            out.write(v.length);
            out.write(v, 0, v.length);
        }
        return Base64.getEncoder().encodeToString(out.toByteArray());
    }
}
