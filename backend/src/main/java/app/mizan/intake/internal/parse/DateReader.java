package app.mizan.intake.internal.parse;

import app.mizan.intake.internal.read.RawCell;
import app.mizan.intake.internal.read.XlsxFiles;
import app.mizan.intake.internal.template.DateFormat;
import app.mizan.platform.text.ArabicText;
import java.math.BigDecimal;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads dates (docs/spec/intake.md 6.4): date cells natively (the workbook's 1900 or 1904 system), text by the
 * template's {@link DateFormat} ({@code YMD}, {@code DMY}, {@code MDY} with {@code / - .} separators and Latin or
 * Arabic-Indic digits, a trailing time ignored), and Excel serial numbers.
 */
public final class DateReader {

    public static final String UNPARSEABLE = "unparseable_date";

    private static final Pattern TOKEN = Pattern.compile("([0-9]{1,4})[/.\\-]([0-9]{1,2})[/.\\-]([0-9]{1,4})");
    private static final Pattern SERIAL = Pattern.compile("[0-9]{1,6}(\\.[0-9]+)?");

    private DateReader() {
    }

    /** The cell's date, or null when it does not read. */
    public static LocalDate read(RawCell cell, DateFormat format, boolean date1904) {
        if (cell.kind() == RawCell.Kind.DATE) {
            return cell.date();
        }
        if (cell.kind() == RawCell.Kind.NUMBER) {
            if (format == DateFormat.EXCEL_SERIAL_1900 || format == DateFormat.EXCEL_SERIAL_1904) {
                return XlsxFiles.serialToDate(cell.number(), format == DateFormat.EXCEL_SERIAL_1904);
            }
            return null;
        }
        return cell.kind() == RawCell.Kind.TEXT ? read(cell.text(), format) : null;
    }

    /** A text date, or null. */
    public static LocalDate read(String raw, DateFormat format) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String text = ArabicText.canonicalize(raw).strip();
        if (format == DateFormat.EXCEL_SERIAL_1900 || format == DateFormat.EXCEL_SERIAL_1904) {
            if (!SERIAL.matcher(text).matches()) {
                return null;
            }
            return XlsxFiles.serialToDate(new BigDecimal(text), format == DateFormat.EXCEL_SERIAL_1904);
        }
        Matcher m = TOKEN.matcher(text);
        if (!m.find() || m.start() != 0) {
            return null;
        }
        String rest = text.substring(m.end()).strip();
        if (!rest.isEmpty() && !rest.matches("[T ]?[0-9]{1,2}:[0-9]{2}(:[0-9]{2})?.*")) {
            return null;
        }
        return of(m.group(1), m.group(2), m.group(3), format);
    }

    /** Every date in a text (a range cell such as {@code من 01/11/2026 إلى 30/11/2026}), in order. */
    public static List<LocalDate> readAll(String raw, DateFormat format) {
        List<LocalDate> dates = new ArrayList<>();
        if (raw == null) {
            return dates;
        }
        Matcher m = TOKEN.matcher(ArabicText.canonicalize(raw));
        while (m.find()) {
            LocalDate date = of(m.group(1), m.group(2), m.group(3), format);
            if (date != null) {
                dates.add(date);
            }
        }
        return dates;
    }

    private static LocalDate of(String a, String b, String c, DateFormat format) {
        try {
            return switch (format) {
                case YMD -> a.length() == 4 ? LocalDate.of(Integer.parseInt(a), Integer.parseInt(b), Integer.parseInt(c))
                        : null;
                case DMY -> LocalDate.of(year(c), Integer.parseInt(b), Integer.parseInt(a));
                case MDY -> LocalDate.of(year(c), Integer.parseInt(a), Integer.parseInt(b));
                default -> null;
            };
        } catch (DateTimeException | NumberFormatException e) {
            return null;
        }
    }

    private static int year(String text) {
        if (text.length() == 4) {
            return Integer.parseInt(text);
        }
        if (text.length() == 2) {
            return 2000 + Integer.parseInt(text);
        }
        throw new NumberFormatException("year " + text);
    }

    /** Whether a canonical text reads as a date in any of YMD, DMY or MDY (layout detection, baseline). */
    public static boolean looksLikeDate(String text) {
        return read(text, DateFormat.YMD) != null || read(text, DateFormat.DMY) != null
                || read(text, DateFormat.MDY) != null;
    }
}
