package app.mizan.ai;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds personal values by pattern, in the order of r3.md 3.9; Arabic-Indic digits count as digits and offsets refer to
 * the original text. Known limit: personal names in free text are not detectable.
 */
public final class PiiDetector {

    private static final Pattern EMAIL =
            Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(?:\\.[A-Za-z0-9-]+)+");
    private static final Pattern IBAN = Pattern.compile("(?<![A-Za-z0-9])(?:EG\\d{2}(?: ?\\d){25}"
            + "|[A-Z]{2}\\d{2}(?: ?[A-Z0-9]{4}){3,7}(?: ?[A-Z0-9]{1,3})?)(?![A-Za-z0-9])");
    // separators only in the shapes people write, so that two dates next to each other are not a phone or a card
    private static final String NO_DATE_NEXT = "(?!\\d*[ -](?:"
            + "(?:19|20)\\d{2}[ -](?:0[1-9]|1[0-2])[ -](?:0[1-9]|[12]\\d|3[01])"
            + "|(?:0[1-9]|[12]\\d|3[01])[ -](?:0[1-9]|1[0-2])[ -](?:19|20)\\d{2})(?!\\d))";
    // the unprefixed Saudi form has ten digits like an AWB, so it does not start right after a prefix such as "NE"
    private static final Pattern PHONE = Pattern.compile("(?<!\\d)(?:(?:\\+|00)20[ -]?1[0125](?:[ -]?\\d){8}"
            + "|201[0125]\\d{8}|01[0125]" + NO_DATE_NEXT + "(?:[ -]?\\d){8}"
            + "|(?:\\+|00)?966[ -]?5\\d(?:[ -]?\\d){7}"
            + "|(?<!(?<![A-Za-z])[A-Za-z]{1,2}-?)05\\d" + NO_DATE_NEXT + "(?:[ -]?\\d){7}"
            + "|\\+(?=[1-9])" + NO_DATE_NEXT + "\\d{1,3}(?:[ -]?\\d){7,13})(?!\\d)");
    private static final Pattern NATIONAL_ID = Pattern.compile("(?<!\\d)[23]\\d{13}(?!\\d)");
    private static final Pattern CARD =
            Pattern.compile("(?<!\\d)(?:\\d{13,19}|\\d{4}([ -])\\d{4}\\1\\d{4}\\1\\d{4})(?!\\d)");
    // not after a prefix of 1-4 letters: AWB and reference shapes such as NE7204109141 are business data
    private static final Pattern ACCOUNT =
            Pattern.compile("(?<!\\d)(?<!(?<![A-Za-z])[A-Za-z]{1,4}-?)\\d{10,}");

    /** As {@link #scan(String)}, without findings inside a known business reference that is written as a whole. */
    public List<PiiFinding> scan(String text, Collection<String> references) {
        List<PiiFinding> findings = scan(text);
        if (findings.isEmpty() || references.isEmpty()) {
            return findings;
        }
        String ascii = asciiDigits(text);
        BitSet known = new BitSet(ascii.length());
        for (String reference : references) {
            if (!reference.isBlank()) {
                Matcher matcher = Pattern.compile("(?<![\\p{L}\\p{N}])" + Pattern.quote(asciiDigits(reference))
                        + "(?![\\p{L}\\p{N}])").matcher(ascii);
                while (matcher.find()) {
                    known.set(matcher.start(), matcher.end());
                }
            }
        }
        return findings.stream().filter(f -> known.nextClearBit(f.start()) < f.end()).toList();
    }

    /** The findings by position; they never overlap. */
    public List<PiiFinding> scan(String text) {
        if (text == null || text.isEmpty()) {
            return List.of();
        }
        String ascii = asciiDigits(text);
        List<PiiFinding> findings = new ArrayList<>();
        BitSet taken = new BitSet(ascii.length());
        find(EMAIL, PiiKind.EMAIL, ascii, taken, findings);
        find(IBAN, PiiKind.IBAN, ascii, taken, findings);
        find(PHONE, PiiKind.PHONE, ascii, taken, findings);
        find(NATIONAL_ID, PiiKind.NATIONAL_ID, ascii, taken, findings);
        find(CARD, PiiKind.CARD, ascii, taken, findings);
        find(ACCOUNT, PiiKind.ACCOUNT, ascii, taken, findings);
        findings.sort(Comparator.comparingInt(PiiFinding::start));
        return List.copyOf(findings);
    }

    private static void find(Pattern pattern, PiiKind kind, String text, BitSet taken, List<PiiFinding> findings) {
        Matcher matcher = pattern.matcher(text);
        while (matcher.find()) {
            int start = matcher.start();
            int end = matcher.end();
            int next = taken.nextSetBit(start);
            if (next >= 0 && next < end) {
                continue;
            }
            if (kind == PiiKind.CARD && !luhn(matcher.group())) {
                continue;
            }
            if (kind == PiiKind.IBAN && matcher.group().chars().filter(Character::isDigit).count() < 10) {
                continue;
            }
            taken.set(start, end);
            findings.add(new PiiFinding(kind, start, end));
        }
    }

    private static boolean luhn(String value) {
        int sum = 0;
        boolean twice = false;
        for (int i = value.length() - 1; i >= 0; i--) {
            char c = value.charAt(i);
            if (c < '0' || c > '9') {
                continue;
            }
            int digit = c - '0';
            if (twice) {
                digit *= 2;
                if (digit > 9) {
                    digit -= 9;
                }
            }
            sum += digit;
            twice = !twice;
        }
        return sum % 10 == 0;
    }

    /** Same length, with U+0660-0669 and U+06F0-06F9 as ASCII digits. */
    private static String asciiDigits(String text) {
        char[] chars = text.toCharArray();
        for (int i = 0; i < chars.length; i++) {
            char c = chars[i];
            if (c >= '\u0660' && c <= '\u0669') {
                chars[i] = (char) ('0' + c - '\u0660');
            } else if (c >= '\u06F0' && c <= '\u06F9') {
                chars[i] = (char) ('0' + c - '\u06F0');
            }
        }
        return new String(chars);
    }
}
