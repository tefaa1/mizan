package app.mizan.tax.internal;

import java.util.Locale;

/**
 * Order references as documents and orders are matched (r2b 4.5); the SQL twin is {@code tax.fn_order_ref_norm}:
 * Arabic-Indic digits to ASCII, upper case, no whitespace, a leading {@code #}, {@code SB} and {@code -} stripped.
 */
public final class OrderReferences {

    private OrderReferences() {
    }

    public static String normalize(String reference) {
        if (reference == null) {
            return null;
        }
        StringBuilder out = new StringBuilder();
        for (char c : reference.strip().toCharArray()) {
            if (c >= '٠' && c <= '٩') {
                out.append((char) ('0' + (c - '٠')));
            } else if (c >= '۰' && c <= '۹') {
                out.append((char) ('0' + (c - '۰')));
            } else if (!Character.isWhitespace(c)) {
                out.append(c);
            }
        }
        String value = out.toString().toUpperCase(Locale.ROOT);
        value = value.replaceFirst("^#?(SB)?-?", "");
        return value.isEmpty() ? null : value;
    }
}
