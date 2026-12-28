package app.mizan.banking.ai;

import app.mizan.banking.internal.SuggestionPort;
import app.mizan.platform.text.ArabicText;
import java.time.LocalDate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Whether a text names a remittance batch: by its reference (any punctuation, or its long number alone) or its period. */
final class BatchNaming {

    private static final Pattern DIGITS = Pattern.compile("\\d+");
    private static final int MIN_NUMBER = 8;

    private BatchNaming() {
    }

    static boolean names(String text, LocalDate bankDate, SuggestionPort.Item item) {
        return namesRef(text, item) || PeriodMention.parse(text, bankDate).stream()
                .anyMatch(p -> p.start().equals(item.periodStart()) && p.end().equals(item.periodEnd()));
    }

    private static boolean namesRef(String text, SuggestionPort.Item item) {
        String ref = compact(item.statementRef());
        if (ref.length() < 4) {
            return false;
        }
        if (compact(text).contains(ref)) {
            return true;
        }
        String number = ref.replaceAll("\\D", "");
        if (number.length() < MIN_NUMBER) {
            return false;
        }
        Matcher m = DIGITS.matcher(ArabicText.canonicalize(text));
        while (m.find()) {
            if (m.group().equals(number)) {
                return true;
            }
        }
        return false;
    }

    private static String compact(String text) {
        return ArabicText.normalizeForMatch(text == null ? "" : text).replaceAll("[^\\p{L}\\p{N}]+", "");
    }
}
