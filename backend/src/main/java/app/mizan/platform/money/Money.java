package app.mizan.platform.money;

import com.fasterxml.jackson.annotation.JsonIgnore;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.Locale;
import java.util.Objects;

/**
 * An amount of money: {@code long} minor units of a supported ISO 4217 currency (SPEC 2.1). Never a floating point
 * number; {@link BigDecimal} only at parse boundaries, with an explicit {@link RoundingMode}. Arithmetic is exact and
 * fails on overflow ({@link ArithmeticException}) or when currencies differ ({@link IllegalArgumentException}).
 *
 * <p>In JSON, amounts travel as integers of minor units with a currency sibling ({@code {"amountMinor": 125050,
 * "currency": "EGP"}}); this record serializes as {@code {"minor": 125050, "currency": "EGP"}}.
 *
 * @param minor    the amount in minor units (piastres for EGP, fils for KWD)
 * @param currency ISO 4217 code, upper case, one of {@link Currencies#supported()}
 */
public record Money(long minor, String currency) implements Comparable<Money> {

    public Money {
        Currencies.requireSupported(currency);
    }

    public static Money of(long minor, String currency) {
        return new Money(minor, currency);
    }

    public static Money zero(String currency) {
        return new Money(0, currency);
    }

    /**
     * Converts a decimal amount in major units (e.g. {@code 1250.505} EGP) to minor units with the given rounding.
     *
     * @throws ArithmeticException when the result does not fit a {@code long}
     */
    public static Money ofMajor(BigDecimal major, String currency, RoundingMode rounding) {
        Objects.requireNonNull(major, "major");
        Objects.requireNonNull(rounding, "rounding");
        int digits = Currencies.minorUnits(currency);
        return new Money(major.setScale(digits, rounding).movePointRight(digits).longValueExact(), currency);
    }

    public Money plus(Money other) {
        requireSameCurrency(other);
        return new Money(Math.addExact(minor, other.minor), currency);
    }

    public Money minus(Money other) {
        requireSameCurrency(other);
        return new Money(Math.subtractExact(minor, other.minor), currency);
    }

    public Money negate() {
        return new Money(Math.negateExact(minor), currency);
    }

    public Money abs() {
        return minor < 0 ? negate() : this;
    }

    @JsonIgnore
    public boolean isZero() {
        return minor == 0;
    }

    @JsonIgnore
    public boolean isPositive() {
        return minor > 0;
    }

    @JsonIgnore
    public boolean isNegative() {
        return minor < 0;
    }

    /** The amount in major units, with the currency's scale (e.g. {@code 1250.50}). */
    public BigDecimal toMajor() {
        return BigDecimal.valueOf(minor, Currencies.minorUnits(currency));
    }

    /**
     * The amount for logs, audit summaries and e-mails: grouped digits, the currency's decimals and the ISO code, e.g.
     * {@code 1,250.50 EGP} or {@code -0.125 KWD}. Screens format amounts themselves (locale, digit set).
     */
    public String format() {
        int digits = Currencies.minorUnits(currency);
        DecimalFormat format = new DecimalFormat(digits == 0 ? "#,##0" : "#,##0." + "0".repeat(digits),
                DecimalFormatSymbols.getInstance(Locale.ROOT));
        return format.format(toMajor()) + " " + currency;
    }

    @Override
    public int compareTo(Money other) {
        requireSameCurrency(other);
        return Long.compare(minor, other.minor);
    }

    @Override
    public String toString() {
        return format();
    }

    private void requireSameCurrency(Money other) {
        Objects.requireNonNull(other, "other");
        if (!currency.equals(other.currency)) {
            throw new IllegalArgumentException("Currency mismatch: " + currency + " and " + other.currency);
        }
    }
}
