package app.mizan.seed.generator;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** Minor-unit arithmetic and the number renderings the provider layouts use (EGP, 2 decimals). */
public final class Amounts {

    private static final char[] ARABIC_INDIC = {'٠', '١', '٢', '٣', '٤', '٥', '٦', '٧', '٨', '٩'};
    /** U+066B ARABIC DECIMAL SEPARATOR. */
    public static final char ARABIC_DECIMAL = '٫';
    /** U+066C ARABIC THOUSANDS SEPARATOR. */
    public static final char ARABIC_THOUSANDS = '٬';

    private Amounts() {
    }

    /** numerator / denominator rounded HALF_UP (half away from zero), exact for any long inputs. */
    public static long divideHalfUp(long numerator, long denominator) {
        return BigDecimal.valueOf(numerator)
                .divide(BigDecimal.valueOf(denominator), 0, RoundingMode.HALF_UP)
                .longValueExact();
    }

    /** amount x basisPoints / 10000, HALF_UP. */
    public static long bp(long amountMinor, long basisPoints) {
        return divideHalfUp(Math.multiplyExact(amountMinor, basisPoints), 10_000L);
    }

    /** The VAT contained in a VAT-inclusive gross amount: gross x rate / (10000 + rate), HALF_UP. */
    public static long vatInGross(long grossMinor, long rateBp) {
        return divideHalfUp(Math.multiplyExact(grossMinor, rateBp), 10_000L + rateBp);
    }

    public static BigDecimal decimal(long minor) {
        return BigDecimal.valueOf(minor, 2);
    }

    /** "1234.50", "-12.00": the plain form used by CSV files and Shopify money strings. */
    public static String plain(long minor) {
        return decimal(minor).toPlainString();
    }

    /** "1,234.50", "-12.00". */
    public static String grouped(long minor) {
        String digits = Long.toString(Math.abs(minor) / 100);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < digits.length(); i++) {
            if (i > 0 && (digits.length() - i) % 3 == 0) {
                sb.append(',');
            }
            sb.append(digits.charAt(i));
        }
        sb.append('.').append(String.format("%02d", Math.abs(minor) % 100));
        return (minor < 0 ? "-" : "") + sb;
    }

    /**
     * The hard Nile layout's amount text: Arabic-Indic digits, U+066C thousands separator, U+066B decimal separator,
     * negatives in parentheses. Example: -123456 becomes "(١٬٢٣٤٫٥٦)".
     */
    public static String arabicIndic(long minor) {
        String latin = grouped(Math.abs(minor));
        StringBuilder sb = new StringBuilder();
        for (char c : latin.toCharArray()) {
            if (c >= '0' && c <= '9') {
                sb.append(ARABIC_INDIC[c - '0']);
            } else if (c == ',') {
                sb.append(ARABIC_THOUSANDS);
            } else if (c == '.') {
                sb.append(ARABIC_DECIMAL);
            } else {
                sb.append(c);
            }
        }
        return minor < 0 ? "(" + sb + ")" : sb.toString();
    }

    /** Arabic-Indic digits for a plain integer (counts on the hard layout's summary sheet). */
    public static String arabicIndicInteger(long value) {
        StringBuilder sb = new StringBuilder();
        for (char c : Long.toString(value).toCharArray()) {
            sb.append(c >= '0' && c <= '9' ? ARABIC_INDIC[c - '0'] : c);
        }
        return sb.toString();
    }

    /** Parses the {@link #arabicIndic(long)} form back to minor units (used by tests and documentation examples). */
    public static long parseArabicIndic(String text) {
        String t = text.strip();
        boolean negative = t.startsWith("(") && t.endsWith(")");
        if (negative) {
            t = t.substring(1, t.length() - 1);
        }
        StringBuilder latin = new StringBuilder();
        for (char c : t.toCharArray()) {
            if (c >= '٠' && c <= '٩') {
                latin.append((char) ('0' + (c - '٠')));
            } else if (c == ARABIC_DECIMAL) {
                latin.append('.');
            } else if (c != ARABIC_THOUSANDS) {
                latin.append(c);
            }
        }
        long minor = new BigDecimal(latin.toString()).movePointRight(2).longValueExact();
        return negative ? -minor : minor;
    }

    /** MT940 amount: comma decimal separator, no grouping, no sign ("1234,50"). */
    public static String mt940(long minor) {
        return decimal(Math.abs(minor)).toPlainString().replace('.', ',');
    }

    /** Whole-unit weight in kilograms with two decimals ("0.65"). Weights are multiples of 10 g, so this is exact. */
    public static String kg(int grams) {
        return BigDecimal.valueOf(grams, 3).setScale(2, RoundingMode.UNNECESSARY).toPlainString();
    }
}
