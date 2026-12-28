package app.mizan.platform.money;

import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * The ISO 4217 currencies Mizan handles and their minor units ({@code EGP} 2, {@code KWD} 3, ...). Amounts are always
 * {@code long} minor units of one of these currencies (SPEC 2.1).
 */
public final class Currencies {

    private static final Map<String, Integer> MINOR_UNITS = Map.of(
            "EGP", 2,
            "SAR", 2,
            "AED", 2,
            "USD", 2,
            "EUR", 2,
            "GBP", 2,
            "KWD", 3,
            "BHD", 3,
            "OMR", 3);

    private Currencies() {
    }

    /** True for a supported ISO code (upper case, e.g. {@code EGP}). */
    public static boolean isSupported(String currency) {
        return currency != null && MINOR_UNITS.containsKey(currency);
    }

    /**
     * Number of minor-unit digits of a supported currency.
     *
     * @throws IllegalArgumentException for an unsupported or null code
     */
    public static int minorUnits(String currency) {
        Integer digits = currency == null ? null : MINOR_UNITS.get(currency);
        if (digits == null) {
            throw new IllegalArgumentException("Unsupported currency: " + currency + "; supported: " + supported());
        }
        return digits;
    }

    /** The supported ISO codes. */
    public static Set<String> supported() {
        return MINOR_UNITS.keySet();
    }

    /** {@code currency} if supported, else {@link IllegalArgumentException}. */
    static String requireSupported(String currency) {
        Objects.requireNonNull(currency, "currency");
        minorUnits(currency);
        return currency;
    }
}
