package app.mizan.intake.internal.parse;

import app.mizan.intake.internal.read.RawCell;
import app.mizan.intake.internal.template.TemplateDsl.NumberFormat;
import app.mizan.intake.internal.template.TemplateDsl.NumberFormat.DigitSet;
import app.mizan.intake.internal.template.TemplateDsl.NumberFormat.SignConvention;
import app.mizan.intake.internal.template.TemplateDsl.NumberFormat.ThousandsSeparator;
import app.mizan.platform.text.ArabicText;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.regex.Pattern;

/**
 * Reads amounts and decimals (docs/spec/intake.md 6.4): the digit set ({@code AUTO} accepts Latin and Arabic-Indic),
 * the decimal and thousands separators (incl. the Arabic {@code ٫} and {@code ٬}), and the sign convention (a leading
 * minus is accepted under every convention). Numeric XLSX cells are read as numbers. Amounts become minor units with
 * {@code RoundingMode.UNNECESSARY}: more decimals than the currency has is {@code too_many_decimals}.
 */
public final class NumberReader {

    /** A cell that does not read as a number; {@link #code()} is the row error code. */
    public static final class NumberProblem extends Exception {

        private final String code;

        NumberProblem(String code, String message) {
            super(message, null, false, false);
            this.code = code;
        }

        public String code() {
            return code;
        }
    }

    public static final String UNPARSEABLE = "unparseable_amount";
    public static final String TOO_MANY_DECIMALS = "too_many_decimals";

    private static final Pattern PLAIN = Pattern.compile("[0-9]+(\\.[0-9]+)?|\\.[0-9]+");
    /** Binary noise of a numeric cell written from a double (e.g. 1469.5700000000002) is rounded away below this. */
    private static final BigDecimal FLOAT_NOISE = new BigDecimal("0.000000001");

    private NumberReader() {
    }

    /** The cell as a decimal; {@code allowSign} false for DEBIT/CREDIT columns read unsigned is not enforced here. */
    public static BigDecimal read(RawCell cell, NumberFormat format) throws NumberProblem {
        if (cell.kind() == RawCell.Kind.NUMBER || (cell.kind() == RawCell.Kind.DATE && cell.number() != null)) {
            return cell.number();
        }
        if (cell.kind() != RawCell.Kind.TEXT) {
            throw new NumberProblem(UNPARSEABLE, "'" + cell.text() + "' is not a number");
        }
        return read(cell.text(), format);
    }

    /** A text as a decimal under {@code format}. */
    public static BigDecimal read(String raw, NumberFormat format) throws NumberProblem {
        if (raw == null || raw.isBlank()) {
            throw new NumberProblem(UNPARSEABLE, "The amount is blank");
        }
        int latin = 0;
        int arabic = 0;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c >= '0' && c <= '9') {
                latin++;
            } else if ((c >= '٠' && c <= '٩') || (c >= '۰' && c <= '۹')) {
                arabic++;
            }
        }
        if (format.digits() == DigitSet.LATIN && arabic > 0) {
            throw new NumberProblem(UNPARSEABLE, "'" + raw + "' has Arabic-Indic digits, the template expects Latin");
        }
        if (format.digits() == DigitSet.ARABIC_INDIC && latin > 0) {
            throw new NumberProblem(UNPARSEABLE, "'" + raw + "' has Latin digits, the template expects Arabic-Indic");
        }
        String text = ArabicText.canonicalize(raw).strip().replace('−', '-');
        boolean negative = false;
        if (text.startsWith("-")) {
            negative = true;
            text = text.substring(1).strip();
        } else if (text.startsWith("+")) {
            text = text.substring(1).strip();
        } else if (format.sign() == SignConvention.PARENTHESES && text.startsWith("(") && text.endsWith(")")) {
            negative = true;
            text = text.substring(1, text.length() - 1).strip();
        } else if (format.sign() == SignConvention.TRAILING_MINUS && text.endsWith("-")) {
            negative = true;
            text = text.substring(0, text.length() - 1).strip();
        }
        StringBuilder plain = new StringBuilder(text.length());
        char decimal = format.decimalSeparator().symbol();
        ThousandsSeparator thousands = format.thousandsSeparator();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == decimal) {
                plain.append('.');
            } else if (thousands != ThousandsSeparator.NONE && c == thousands.symbol()) {
                continue;
            } else if (thousands == ThousandsSeparator.SPACE && Character.isWhitespace(c)) {
                continue;
            } else {
                plain.append(c);
            }
        }
        String number = plain.toString();
        if (!PLAIN.matcher(number).matches()) {
            throw new NumberProblem(UNPARSEABLE, "'" + raw + "' is not a number in the template's format");
        }
        BigDecimal value = new BigDecimal(number);
        return negative ? value.negate() : value;
    }

    /** {@code value} in minor units of a currency with {@code scale} decimals. */
    public static long toMinor(BigDecimal value, int scale, boolean fromNumericCell) throws NumberProblem {
        BigDecimal scaled;
        try {
            scaled = value.setScale(scale, RoundingMode.UNNECESSARY);
        } catch (ArithmeticException e) {
            BigDecimal rounded = value.setScale(scale, RoundingMode.HALF_UP);
            if (fromNumericCell && rounded.subtract(value).abs().compareTo(FLOAT_NOISE) < 0) {
                scaled = rounded;
            } else {
                throw new NumberProblem(TOO_MANY_DECIMALS, value.toPlainString() + " has more than " + scale
                        + " decimals");
            }
        }
        try {
            return scaled.movePointRight(scale).longValueExact();
        } catch (ArithmeticException e) {
            throw new NumberProblem(UNPARSEABLE, value.toPlainString() + " is too large");
        }
    }

    /** Whether a canonical text reads as a number in any common form (layout detection, baseline). */
    public static boolean looksNumeric(String text) {
        if (text == null) {
            return false;
        }
        String t = ArabicText.canonicalize(text).strip().replace('−', '-');
        if (t.startsWith("(") && t.endsWith(")")) {
            t = t.substring(1, t.length() - 1);
        }
        if (t.endsWith("-")) {
            t = t.substring(0, t.length() - 1);
        }
        if (t.startsWith("-") || t.startsWith("+")) {
            t = t.substring(1);
        }
        t = t.replace("٬", "").replace("٫", ".").replace(",", "").replace(" ", "");
        return PLAIN.matcher(t).matches();
    }
}
