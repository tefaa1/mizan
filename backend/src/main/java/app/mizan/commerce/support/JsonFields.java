package app.mizan.commerce.support;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import app.mizan.platform.money.Money;
import tools.jackson.databind.JsonNode;

/**
 * Null-safe readers of webhook bodies: a missing member and an explicit JSON null both read as {@code null}; a value
 * of the wrong shape is a {@link CommerceRejected} with code {@code malformed_body}.
 */
public final class JsonFields {

    private JsonFields() {
    }

    /** True when the member is absent or JSON null. */
    public static boolean absent(JsonNode node) {
        return node == null || node.isNull() || node.isMissingNode();
    }

    /** The member as text, {@code null} when absent; numbers are rendered as text. */
    public static String text(JsonNode parent, String name) {
        JsonNode node = parent == null ? null : parent.get(name);
        if (absent(node)) {
            return null;
        }
        if (node.isContainer()) {
            throw malformed(name, "is not a scalar");
        }
        return node.asString();
    }

    /** The member as trimmed text, {@code null} when absent or blank. */
    public static String trimmed(JsonNode parent, String name) {
        String value = text(parent, name);
        return value == null || value.isBlank() ? null : value.strip();
    }

    /** A required text member. */
    public static String requiredText(JsonNode parent, String name) {
        String value = trimmed(parent, name);
        if (value == null) {
            throw malformed(name, "is required");
        }
        return value;
    }

    /** The member as a long (a JSON integer or an integer string), {@code null} when absent. */
    public static Long longValue(JsonNode parent, String name) {
        JsonNode node = parent == null ? null : parent.get(name);
        if (absent(node)) {
            return null;
        }
        try {
            if (node.isIntegralNumber()) {
                return node.longValue();
            }
            if (node.isNumber()) {
                return node.decimalValue().longValueExact();
            }
            return new BigDecimal(node.asString().strip()).longValueExact();
        } catch (ArithmeticException | NumberFormatException e) {
            throw malformed(name, "is not an integer: " + node);
        }
    }

    /** A required long member. */
    public static long requiredLong(JsonNode parent, String name) {
        Long value = longValue(parent, name);
        if (value == null) {
            throw malformed(name, "is required");
        }
        return value;
    }

    /** The member as an int, {@code null} when absent. */
    public static Integer intValue(JsonNode parent, String name) {
        Long value = longValue(parent, name);
        if (value == null) {
            return null;
        }
        if (value > Integer.MAX_VALUE || value < Integer.MIN_VALUE) {
            throw malformed(name, "is out of range: " + value);
        }
        return value.intValue();
    }

    /** The member as a decimal, {@code null} when absent. */
    public static BigDecimal decimal(JsonNode parent, String name) {
        JsonNode node = parent == null ? null : parent.get(name);
        if (absent(node)) {
            return null;
        }
        try {
            return node.isNumber() ? node.decimalValue() : new BigDecimal(node.asString().strip());
        } catch (NumberFormatException e) {
            throw malformed(name, "is not a decimal: " + node);
        }
    }

    /**
     * A Shopify money member (a decimal string in major units) in minor units of {@code currency}, {@code null} when
     * absent. More decimals than the currency has is malformed (docs/spec/commerce.md 7.1).
     */
    public static Long money(JsonNode parent, String name, String currency) {
        BigDecimal major = decimal(parent, name);
        if (major == null) {
            return null;
        }
        try {
            return Money.ofMajor(major, currency, RoundingMode.UNNECESSARY).minor();
        } catch (ArithmeticException e) {
            throw malformed(name, "has more decimals than " + currency + " allows: " + major);
        }
    }

    /** A Shopify money member, 0 when absent. */
    public static long moneyOrZero(JsonNode parent, String name, String currency) {
        Long value = money(parent, name, currency);
        return value == null ? 0 : value;
    }

    /** An ISO-8601 timestamp with an offset ({@code 2026-11-03T14:05:00+02:00}) or an instant, {@code null} when absent. */
    public static Instant instant(JsonNode parent, String name) {
        String value = trimmed(parent, name);
        if (value == null) {
            return null;
        }
        try {
            return OffsetDateTime.parse(value).toInstant();
        } catch (DateTimeParseException e) {
            try {
                return Instant.parse(value);
            } catch (DateTimeParseException again) {
                throw malformed(name, "is not an ISO-8601 timestamp: " + value);
            }
        }
    }

    /** A required timestamp member. */
    public static Instant requiredInstant(JsonNode parent, String name) {
        Instant value = instant(parent, name);
        if (value == null) {
            throw malformed(name, "is required");
        }
        return value;
    }

    public static CommerceRejected malformed(String member, String problem) {
        return new CommerceRejected("malformed_body", member + " " + problem);
    }
}
