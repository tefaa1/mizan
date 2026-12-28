package app.mizan.intake.internal.read;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The built-in MT940 parser (docs/spec/intake.md 8.5): {@code :20:} reference, {@code :25:} account, {@code :28C:}
 * statement number, {@code :60F:}/{@code :60M:} opening balance, {@code :61:} entries each followed by an optional
 * {@code :86:} narration, {@code :62F:}/{@code :62M:} closing balance. Optional SWIFT blocks ({@code {1:F01BIC...}})
 * give the sender BIC; the file ends with a line {@code -}.
 */
public final class Mt940 {

    private static final Pattern TAG = Pattern.compile("^:([0-9]{2}[A-Z]?):(.*)$");
    private static final Pattern BALANCE = Pattern.compile("^([CD])([0-9]{6})([A-Z]{3})([0-9]+(?:,[0-9]*)?)$");
    private static final Pattern ENTRY = Pattern.compile(
            "^([0-9]{6})([0-9]{4})?(RC|RD|C|D)([A-Z])?([0-9]+(?:,[0-9]*)?)([A-Z][A-Z0-9]{3})([^/]*?)(?://(.*))?$");
    private static final Pattern BIC = Pattern.compile("\\{1:F01([A-Z0-9]{8})([A-Z0-9]{4})?");

    private Mt940() {
    }

    /** A balance line: date, currency and signed amount (credit positive). */
    public record Balance(LocalDate date, String currency, BigDecimal amount) {
    }

    /**
     * One {@code :61:} entry with its {@code :86:} narration.
     *
     * @param ordinal         1.. in file order (the line's source row)
     * @param amount          signed: credit positive, debit negative
     * @param customerRef     the reference for the account owner, null for {@code NONREF}
     */
    public record Entry(int ordinal, LocalDate valueDate, LocalDate bookingDate, BigDecimal amount,
            String transactionCode, String customerRef, String bankRef, String narration) {
    }

    /** A parsed statement. */
    public record Statement(String reference, String accountRef, String statementNumber, String bic,
            Balance opening, Balance closing, List<Entry> entries) {
    }

    /** Whether the text carries the mandatory tags (sniffing). */
    public static boolean looksLike(String text) {
        return text.contains(":20:") && text.contains(":25:")
                && (text.contains(":60F:") || text.contains(":60M:"))
                && (text.contains(":62F:") || text.contains(":62M:"));
    }

    /** The sender BIC of a {@code {1:F01...}} block, or the empty string. */
    public static String bic(String text) {
        Matcher m = BIC.matcher(text);
        return m.find() ? m.group(1) + (m.group(2) == null || m.group(2).equals("XXXX") ? "" : m.group(2)) : "";
    }

    /** Parses the text; a malformed tag is a {@link ReadFailure} (UNSUPPORTED_FORMAT). */
    public static Statement parse(String text) {
        String reference = null;
        String account = null;
        String number = null;
        Balance opening = null;
        Balance closing = null;
        List<Entry> entries = new ArrayList<>();
        String pendingEntry = null;
        StringBuilder narration = null;
        String currentTag = null;
        List<String[]> tags = new ArrayList<>();
        for (String raw : text.split("\r?\n")) {
            String line = raw.strip();
            if (line.isEmpty() || line.equals("-") || line.startsWith("{") || line.startsWith("-}")) {
                continue;
            }
            Matcher m = TAG.matcher(line);
            if (m.matches()) {
                tags.add(new String[] {m.group(1), m.group(2)});
                currentTag = m.group(1);
            } else if (currentTag != null && !tags.isEmpty()) {
                // continuation line (multi-line :86: or :61: supplementary details)
                String[] last = tags.getLast();
                last[1] = last[1] + (currentTag.equals("86") ? " " : "\n") + line;
            }
        }
        for (String[] tag : tags) {
            String name = tag[0];
            String value = tag[1].strip();
            switch (name) {
                case "20" -> reference = value;
                case "25" -> account = value;
                case "28C", "28" -> number = value;
                case "60F", "60M" -> opening = balance(value, name);
                case "62F", "62M" -> closing = balance(value, name);
                case "61" -> {
                    if (pendingEntry != null) {
                        entries.add(entry(entries.size() + 1, pendingEntry, null));
                    }
                    pendingEntry = value;
                }
                case "86" -> {
                    if (pendingEntry != null) {
                        entries.add(entry(entries.size() + 1, pendingEntry, value));
                        pendingEntry = null;
                    }
                }
                default -> {
                    // other tags (64, 65, ...) carry nothing the canonical lines need
                }
            }
        }
        if (pendingEntry != null) {
            entries.add(entry(entries.size() + 1, pendingEntry, null));
        }
        if (reference == null || account == null || opening == null || closing == null) {
            throw ReadFailure.unsupported("The MT940 file lacks :20:, :25:, :60F: or :62F:");
        }
        return new Statement(reference, account, number, bic(text), opening, closing, List.copyOf(entries));
    }

    private static Balance balance(String value, String tag) {
        Matcher m = BALANCE.matcher(value);
        if (!m.matches()) {
            throw ReadFailure.unsupported("Unreadable :" + tag + ": balance '" + value + "'");
        }
        BigDecimal amount = amount(m.group(4));
        return new Balance(yymmdd(m.group(2)), m.group(3), m.group(1).equals("D") ? amount.negate() : amount);
    }

    private static Entry entry(int ordinal, String value, String narration) {
        String first = value.lines().findFirst().orElse("");
        Matcher m = ENTRY.matcher(first);
        if (!m.matches()) {
            throw ReadFailure.unsupported("Unreadable :61: entry '" + first + "'");
        }
        LocalDate valueDate = yymmdd(m.group(1));
        LocalDate booking = valueDate;
        if (m.group(2) != null) {
            int month = Integer.parseInt(m.group(2).substring(0, 2));
            int day = Integer.parseInt(m.group(2).substring(2));
            int year = valueDate.getYear();
            if (month - valueDate.getMonthValue() > 6) {
                year--;
            } else if (valueDate.getMonthValue() - month > 6) {
                year++;
            }
            booking = LocalDate.of(year, month, day);
        }
        String mark = m.group(3);
        BigDecimal amount = amount(m.group(5));
        boolean debit = mark.equals("D") || mark.equals("RC");
        String customer = m.group(7) == null ? null : m.group(7).strip();
        if (customer != null && (customer.isEmpty() || customer.toUpperCase(Locale.ROOT).equals("NONREF"))) {
            customer = null;
        }
        String bank = m.group(8) == null || m.group(8).isBlank() ? null : m.group(8).strip();
        return new Entry(ordinal, valueDate, booking, debit ? amount.negate() : amount, m.group(6), customer, bank,
                narration == null || narration.isBlank() ? null : narration.strip());
    }

    private static BigDecimal amount(String text) {
        String plain = text.replace(',', '.');
        if (plain.endsWith(".")) {
            plain = plain + "0";
        }
        return new BigDecimal(plain);
    }

    private static LocalDate yymmdd(String text) {
        int yy = Integer.parseInt(text.substring(0, 2));
        return LocalDate.of(2000 + yy, Integer.parseInt(text.substring(2, 4)), Integer.parseInt(text.substring(4, 6)));
    }
}
