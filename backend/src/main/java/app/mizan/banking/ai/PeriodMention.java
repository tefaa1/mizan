package app.mizan.banking.ai;

import app.mizan.platform.text.ArabicText;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A period written in a narration: {@code 18-19 نوفمبر}, {@code من ٢٦ إلى ٣٠ نوفمبر} or {@code 1 to 3 Dec 2026} (r3.md 5.4).
 * Positions refer to the canonical text.
 */
record PeriodMention(LocalDate start, LocalDate end, int from, int to) {

    private static final Map<String, Integer> MONTHS = months();
    private static final Pattern MENTION = Pattern.compile("(?<!\\d)(\\d{1,2})\\s*(?:-|–|—|إلى|الى|to)\\s*(\\d{1,2})\\s+("
            + String.join("|", MONTHS.keySet().stream().sorted((a, b) -> b.length() - a.length()).toList())
            + ")(?!\\p{L})(?:\\s+(\\d{4})(?!\\d))?", Pattern.CASE_INSENSITIVE);

    /**
     * The mentions in the text, in order. Without a year it is the bank line's, or the one before when the month is
     * later than the line's.
     */
    static List<PeriodMention> parse(String text, LocalDate bankDate) {
        List<PeriodMention> mentions = new ArrayList<>();
        Matcher m = MENTION.matcher(ArabicText.canonicalize(text == null ? "" : text));
        while (m.find()) {
            int month = MONTHS.get(m.group(3).toLowerCase(Locale.ROOT));
            int year = m.group(4) != null ? Integer.parseInt(m.group(4))
                    : month > bankDate.getMonthValue() ? bankDate.getYear() - 1 : bankDate.getYear();
            try {
                LocalDate start = LocalDate.of(year, month, Integer.parseInt(m.group(1)));
                LocalDate end = LocalDate.of(year, month, Integer.parseInt(m.group(2)));
                if (!end.isBefore(start)) {
                    mentions.add(new PeriodMention(start, end, m.start(), m.end()));
                }
            } catch (DateTimeException e) {
                // "31-32 نوفمبر" is not a period
            }
        }
        return mentions;
    }

    private static Map<String, Integer> months() {
        String[][] names = {
            {"يناير", "january", "jan"}, {"فبراير", "february", "feb"}, {"مارس", "march", "mar"},
            {"أبريل", "ابريل", "إبريل", "april", "apr"}, {"مايو", "may"}, {"يونيو", "يونيه", "june", "jun"},
            {"يوليو", "يوليه", "july", "jul"}, {"أغسطس", "اغسطس", "august", "aug"},
            {"سبتمبر", "september", "sep"}, {"أكتوبر", "اكتوبر", "october", "oct"},
            {"نوفمبر", "november", "nov"}, {"ديسمبر", "december", "dec"}};
        Map<String, Integer> months = new TreeMap<>();
        for (int i = 0; i < names.length; i++) {
            for (String name : names[i]) {
                months.put(name, i + 1);
            }
        }
        return months;
    }
}
