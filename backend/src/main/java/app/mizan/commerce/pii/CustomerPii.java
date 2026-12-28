package app.mizan.commerce.pii;

import app.mizan.platform.text.ArabicText;
import java.util.Locale;

/**
 * The customer data commerce keeps (docs/spec/commerce.md 10): the matching forms of the name and phone that the blind
 * indexes hash, and the masked display label. Email and street address are not stored (data minimisation).
 *
 * @param name           {@code first + " " + last} as received, {@code null} without a name
 * @param phone          the phone as received, {@code null} without one
 * @param normalizedName {@code ArabicText.normalizeForMatch(name)}
 * @param e164Phone      the phone in E.164 ({@code +201012345678})
 * @param label          {@code M.S. ···821}: initials and the last 3 phone digits
 */
public record CustomerPii(String name, String phone, String normalizedName, String e164Phone, String label) {

    private static final String MASK = "···";

    /** The PII of a customer from the store's first name, last name and phone (any may be {@code null}). */
    public static CustomerPii of(String firstName, String lastName, String phone) {
        String first = blankToNull(firstName);
        String last = blankToNull(lastName);
        String name = first == null && last == null ? null
                : first == null ? last : last == null ? first : first + " " + last;
        String rawPhone = blankToNull(phone);
        String e164 = e164(rawPhone);
        return new CustomerPii(name, rawPhone, name == null ? null : blankToNull(ArabicText.normalizeForMatch(name)),
                e164, label(first, last, e164));
    }

    /**
     * The E.164 form of a phone: canonical digits (Arabic-Indic digits mapped), separators dropped; an Egyptian mobile
     * {@code 01xxxxxxxxx} becomes {@code +201xxxxxxxxx}, {@code 0020...} becomes {@code +20...}, {@code 20...} with 12
     * digits becomes {@code +20...}. {@code null} when there are no digits.
     */
    public static String e164(String phone) {
        if (phone == null) {
            return null;
        }
        String canonical = ArabicText.canonicalize(phone).strip();
        boolean plus = canonical.startsWith("+");
        String digits = canonical.replaceAll("[^0-9]", "");
        if (digits.isEmpty()) {
            return null;
        }
        if (plus) {
            return "+" + digits;
        }
        if (digits.startsWith("00")) {
            return "+" + digits.substring(2);
        }
        if (digits.length() == 11 && digits.startsWith("01")) {
            return "+20" + digits.substring(1);
        }
        if (digits.length() == 12 && digits.startsWith("20")) {
            return "+" + digits;
        }
        return "+" + digits;
    }

    /** {@code M.S. ···821}; initials only without a phone; {@code null} without a name and a phone. */
    public static String label(String firstName, String lastName, String e164Phone) {
        StringBuilder label = new StringBuilder();
        appendInitial(label, firstName);
        appendInitial(label, lastName);
        if (e164Phone != null) {
            String digits = e164Phone.replaceAll("[^0-9]", "");
            if (!digits.isEmpty()) {
                if (!label.isEmpty()) {
                    label.append(' ');
                }
                label.append(MASK).append(digits.substring(Math.max(0, digits.length() - 3)));
            }
        }
        return label.isEmpty() ? null : label.toString();
    }

    private static void appendInitial(StringBuilder label, String part) {
        String value = blankToNull(part);
        if (value != null) {
            label.appendCodePoint(Character.toUpperCase(value.codePointAt(0))).append('.');
        }
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    /** Lower-case ASCII form used in logs; never the plaintext. */
    @Override
    public String toString() {
        return "CustomerPii[label=" + (label == null ? "-" : label.toLowerCase(Locale.ROOT)) + "]";
    }
}
