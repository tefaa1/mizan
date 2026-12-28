package app.mizan.commerce;

import app.mizan.platform.text.ArabicText;

/**
 * AWB and order-reference normalisation, the Java twin of the SQL function {@code commerce.fn_normalize_awb} (the
 * contract IT compares both): {@linkplain ArabicText#canonicalize canonical text} (NFKC, bidi marks dropped, Arabic-Indic
 * digits to ASCII), then only ASCII letters and digits, upper case. An empty result is {@code null}.
 * {@code "ne-720 410 7825"} becomes {@code "NE7204107825"}, {@code "#SB7510"} becomes {@code "SB7510"}.
 *
 * <p>The normalised AWB is the shipment's matching key and the suffix of its Cash-at-courier open-item key
 * {@code SHIPMENT:{awb}}; every {@code awb} member of a commerce business event is normalised.
 */
public final class Awb {

    /** Prefix of the open-item key of a shipment's Cash-at-courier item (SPEC 4.3). */
    public static final String OPEN_ITEM_PREFIX = "SHIPMENT:";

    private Awb() {
    }

    /** The comparison form of an AWB or order reference; {@code null} for {@code null} or a reference without letters or digits. */
    public static String normalize(String reference) {
        if (reference == null) {
            return null;
        }
        String canonical = ArabicText.canonicalize(reference);
        StringBuilder normalized = new StringBuilder(canonical.length());
        for (int i = 0; i < canonical.length(); i++) {
            char c = canonical.charAt(i);
            if ((c >= '0' && c <= '9') || (c >= 'A' && c <= 'Z')) {
                normalized.append(c);
            } else if (c >= 'a' && c <= 'z') {
                normalized.append((char) (c - ('a' - 'A')));
            }
        }
        return normalized.isEmpty() ? null : normalized.toString();
    }

    /**
     * The open-item key {@code SHIPMENT:{normalised awb}} of a shipment.
     *
     * @throws IllegalArgumentException when the AWB normalises to nothing
     */
    public static String openItemKey(String awb) {
        String normalized = normalize(awb);
        if (normalized == null) {
            throw new IllegalArgumentException("Not an AWB: " + awb);
        }
        return OPEN_ITEM_PREFIX + normalized;
    }
}
