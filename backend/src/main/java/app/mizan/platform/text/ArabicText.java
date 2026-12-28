package app.mizan.platform.text;

import java.math.BigDecimal;
import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Canonical forms of imported text (PRODUCT 8.6), shared by every module that reads statements, files or webhooks.
 *
 * <ul>
 *   <li>{@link #canonicalize}: what is stored. NFKC; the bidi marks U+200E, U+200F, U+061C and the no-break spaces
 *       U+00A0 and U+202F stripped; Arabic-Indic (U+0660-0669) and Extended Arabic-Indic (U+06F0-06F9) digits mapped
 *       to ASCII. Letters are left alone.</li>
 *   <li>{@link #normalizeForMatch}: what is compared. The canonical form, then alef forms (U+0622, U+0623, U+0625,
 *       U+0671) unified to U+0627, alef maksura and Farsi yeh (U+0649, U+06CC) to yaa U+064A, taa marbuta U+0629 to haa
 *       U+0647, tatweel and harakat removed, lower-cased (ROOT), whitespace collapsed and trimmed. Never stored or
 *       shown: two different names may normalize to the same key.</li>
 *   <li>{@link #parseDecimal}: amounts. The canonical form; {@code '٫'} (U+066B) is the decimal separator and
 *       {@code '٬'} (U+066C) a thousands separator, next to the ASCII {@code '.'} and {@code ','}.</li>
 * </ul>
 */
public final class ArabicText {

    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    /** Tatweel and the harakat (fathatan .. sukun, superscript alef). */
    private static final Pattern DIACRITICS = Pattern.compile("[\\u0640\\u064B-\\u0652\\u0670]");
    private static final Pattern DECIMAL = Pattern.compile("[+-]?(\\d+(\\.\\d*)?|\\.\\d+)");

    private ArabicText() {
    }

    /**
     * The stored form of imported text: NFKC, bidi marks and no-break spaces stripped, Arabic digits mapped to ASCII.
     * {@code null} stays {@code null}.
     */
    public static String canonicalize(String text) {
        if (text == null) {
            return null;
        }
        StringBuilder stripped = new StringBuilder(text.length());
        text.codePoints().forEach(cp -> {
            switch (cp) {
                case 0x200E, 0x200F, 0x061C, 0x00A0, 0x202F -> {
                    // bidi marks and no-break spaces are stripped
                }
                default -> stripped.appendCodePoint(cp);
            }
        });
        String normalized = Normalizer.normalize(stripped, Normalizer.Form.NFKC);
        StringBuilder result = new StringBuilder(normalized.length());
        normalized.codePoints().forEach(cp -> result.appendCodePoint(asciiDigit(cp)));
        return result.toString();
    }

    /**
     * The comparison key of a name, reference or narration: {@link #canonicalize canonical}, Arabic letter forms
     * unified, diacritics and tatweel removed, lower case, single spaces. {@code null} stays {@code null}.
     */
    public static String normalizeForMatch(String text) {
        if (text == null) {
            return null;
        }
        String canonical = DIACRITICS.matcher(canonicalize(text)).replaceAll("");
        StringBuilder unified = new StringBuilder(canonical.length());
        canonical.codePoints().forEach(cp -> unified.appendCodePoint(switch (cp) {
            case 0x0622, 0x0623, 0x0625, 0x0671 -> 0x0627; // alef with madda / hamza above / hamza below / wasla
            case 0x0649, 0x06CC -> 0x064A; // alef maksura, Farsi yeh -> yaa
            case 0x0629 -> 0x0647; // taa marbuta -> haa
            default -> cp;
        }));
        return WHITESPACE.matcher(unified.toString().toLowerCase(Locale.ROOT)).replaceAll(" ").strip();
    }

    /**
     * Parses an amount written with ASCII or Arabic digits: {@code "١٬٢٥٠٫٥٠"}, {@code "1,250.50"} and
     * {@code "1250.5"} all give {@code 1250.50}/{@code 1250.5}. Thousands separators ({@code ','}, {@code '٬'}) and
     * spaces are dropped, {@code '٫'} is the decimal point; a leading sign or a trailing minus is allowed.
     *
     * @throws NumberFormatException when the text is not a decimal number
     */
    public static BigDecimal parseDecimal(String text) {
        return parseDecimal(text, '.', ',');
    }

    /**
     * Like {@link #parseDecimal(String)} with explicit ASCII separators, e.g. {@code (',', '.')} for {@code 1.250,50}.
     * The Arabic separators keep their meaning either way.
     *
     * @throws NumberFormatException when the text is not a decimal number
     */
    public static BigDecimal parseDecimal(String text, char decimalSeparator, char groupingSeparator) {
        if (text == null) {
            throw new NumberFormatException("No number: null");
        }
        if (decimalSeparator == groupingSeparator) {
            throw new IllegalArgumentException("The decimal and grouping separators must differ");
        }
        String canonical = canonicalize(text).strip();
        StringBuilder plain = new StringBuilder(canonical.length());
        for (int i = 0; i < canonical.length(); i++) {
            char c = canonical.charAt(i);
            if (c == '٫' || c == decimalSeparator) {
                plain.append('.');
            } else if (c == '٬' || c == groupingSeparator || Character.isWhitespace(c)) {
                // thousands separators and spaces carry no value
            } else if (c == '−') {
                plain.append('-'); // the minus sign
            } else {
                plain.append(c);
            }
        }
        String number = plain.toString();
        if (number.endsWith("-") && !number.startsWith("-") && !number.startsWith("+")) {
            number = "-" + number.substring(0, number.length() - 1); // trailing minus: "125.00-"
        }
        if (!DECIMAL.matcher(number).matches()) {
            throw new NumberFormatException("Not a decimal number: " + text);
        }
        return new BigDecimal(number);
    }

    private static int asciiDigit(int cp) {
        if (cp >= 0x0660 && cp <= 0x0669) {
            return '0' + (cp - 0x0660);
        }
        if (cp >= 0x06F0 && cp <= 0x06F9) {
            return '0' + (cp - 0x06F0);
        }
        return cp;
    }
}
