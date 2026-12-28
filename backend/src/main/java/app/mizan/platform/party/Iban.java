package app.mizan.platform.party;

import java.math.BigInteger;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/** IBAN canonical form and validation (country length and ISO 13616 mod-97); r2a 6.3 P3 (422 {@code invalid_iban}). */
public final class Iban {

    private static final Map<String, Integer> LENGTHS = Map.ofEntries(
            Map.entry("EG", 29), Map.entry("SA", 24), Map.entry("AE", 23), Map.entry("BH", 22), Map.entry("KW", 30),
            Map.entry("QA", 29), Map.entry("JO", 30), Map.entry("GB", 22), Map.entry("DE", 22), Map.entry("FR", 27),
            Map.entry("NL", 18), Map.entry("IE", 22), Map.entry("IT", 27), Map.entry("ES", 24), Map.entry("TR", 26));

    private Iban() {
    }

    /** No spaces, upper case. */
    public static String canonical(String raw) {
        return raw == null ? "" : raw.replaceAll("[\\s-]", "").toUpperCase(Locale.ROOT);
    }

    /** The canonical IBAN when it is valid. */
    public static Optional<String> parse(String raw) {
        String iban = canonical(raw);
        if (!iban.matches("^[A-Z]{2}[0-9]{2}[A-Z0-9]{8,30}$")) {
            return Optional.empty();
        }
        Integer length = LENGTHS.get(iban.substring(0, 2));
        if (length != null && iban.length() != length) {
            return Optional.empty();
        }
        return mod97(iban) == 1 ? Optional.of(iban) : Optional.empty();
    }

    static int mod97(String iban) {
        String rearranged = iban.substring(4) + iban.substring(0, 4);
        StringBuilder digits = new StringBuilder();
        for (char c : rearranged.toCharArray()) {
            digits.append(Character.isDigit(c) ? String.valueOf(c) : String.valueOf(c - 'A' + 10));
        }
        return new BigInteger(digits.toString()).mod(BigInteger.valueOf(97)).intValue();
    }

    public static String last4(String canonical) {
        return canonical.substring(canonical.length() - 4);
    }
}
