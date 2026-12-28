package app.mizan.disputes.internal;

import app.mizan.disputes.web.EvidenceDigits;
import app.mizan.platform.money.Money;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;

/**
 * Digit sets of a document (docs/spec/disputes.md 9.5): amounts, dates and counts are written in Latin or Arabic-Indic
 * digits; AWBs and references never change.
 */
public final class Digits {

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    private Digits() {
    }

    /** {@code value} with every Latin digit replaced by its Arabic-Indic twin (U+0660..U+0669) when asked. */
    public static String digits(String value, EvidenceDigits digits) {
        if (value == null || digits != EvidenceDigits.ARABIC_INDIC) {
            return value;
        }
        StringBuilder out = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            out.append(c >= '0' && c <= '9' ? (char) ('٠' + (c - '0')) : c);
        }
        return out.toString();
    }

    /** An amount with grouping, the currency's decimals and the ISO code: {@code 1,250.50 EGP} or {@code ١٬٢٥٠٫٥٠ EGP}. */
    public static String amount(long minor, String currency, EvidenceDigits digits) {
        String latin = Money.of(minor, currency).format();
        if (digits != EvidenceDigits.ARABIC_INDIC) {
            return latin;
        }
        int space = latin.lastIndexOf(' ');
        String number = latin.substring(0, space).replace(',', '٬').replace('.', '٫');
        return digits(number, digits) + latin.substring(space);
    }

    /** A date as {@code dd/MM/yyyy}; empty for null. */
    public static String date(LocalDate date, EvidenceDigits digits) {
        return date == null ? "" : digits(DATE.format(date), digits);
    }

    /** A whole number. */
    public static String count(long value, EvidenceDigits digits) {
        return digits(Long.toString(value), digits);
    }
}
