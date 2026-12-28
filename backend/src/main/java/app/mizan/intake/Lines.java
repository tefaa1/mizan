package app.mizan.intake;

import java.util.regex.Pattern;

/** Shared argument checks of the canonical line records. */
final class Lines {

    private static final Pattern CURRENCY = Pattern.compile("[A-Z]{3}");

    private Lines() {
    }

    static void requireLineNo(int lineNo) {
        if (lineNo < 1) {
            throw new IllegalArgumentException("lineNo must be 1 or more, was " + lineNo);
        }
    }

    static void requireCurrency(String currency) {
        if (currency == null || !CURRENCY.matcher(currency).matches()) {
            throw new IllegalArgumentException("currency must be an ISO 4217 code, was " + currency);
        }
    }

    static String requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " is required");
        }
        return value;
    }

    static void requireNotNegative(long value, String name) {
        if (value < 0) {
            throw new IllegalArgumentException(name + " must not be negative, was " + value);
        }
    }
}
