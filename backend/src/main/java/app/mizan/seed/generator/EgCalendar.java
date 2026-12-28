package app.mizan.seed.generator;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.Set;
import java.util.TreeSet;

/**
 * The EG business calendar of SPEC 6.5 (seed data, every date "verify per client"): weekend Friday and Saturday plus
 * the 2026-2027 public holidays. The generator counts lags, statement dates and claim deadlines with it, so its
 * numbers agree with the platform's {@code platform_add_business_days} / {@code platform_business_days_between}.
 *
 * <p>Semantics (the same as the platform functions):
 * <ul>
 *   <li>{@link #businessDaysBetween(LocalDate, LocalDate)} counts business days in the half-open interval (a, b];
 *       it is negative when b is before a.</li>
 *   <li>{@link #addBusinessDays(LocalDate, int)} moves |n| business days forward (n &gt; 0) or backward (n &lt; 0),
 *       counting only business days; n = 0 returns d unchanged.</li>
 * </ul>
 */
public final class EgCalendar {

    public static final EgCalendar INSTANCE = new EgCalendar();

    private static final Set<LocalDate> HOLIDAYS = new TreeSet<>();

    static {
        String[] y2026 = {"01-07", "01-25", "03-20", "03-21", "03-22", "04-12", "04-13", "04-25", "05-01", "05-26",
                "05-27", "05-28", "05-29", "06-16", "06-30", "07-23", "08-25", "10-06"};
        String[] y2027 = {"01-07", "01-25", "03-09", "03-10", "03-11", "04-25", "05-01", "05-02", "05-16", "05-17",
                "05-18", "05-19", "06-06", "06-30", "07-23", "08-15", "10-06"};
        for (String d : y2026) {
            HOLIDAYS.add(LocalDate.parse("2026-" + d));
        }
        for (String d : y2027) {
            HOLIDAYS.add(LocalDate.parse("2027-" + d));
        }
    }

    private EgCalendar() {
    }

    public Set<LocalDate> holidays() {
        return Set.copyOf(HOLIDAYS);
    }

    public boolean isBusinessDay(LocalDate d) {
        DayOfWeek w = d.getDayOfWeek();
        return w != DayOfWeek.FRIDAY && w != DayOfWeek.SATURDAY && !HOLIDAYS.contains(d);
    }

    public LocalDate addBusinessDays(LocalDate d, int n) {
        LocalDate cur = d;
        int step = n >= 0 ? 1 : -1;
        int remaining = Math.abs(n);
        while (remaining > 0) {
            cur = cur.plusDays(step);
            if (isBusinessDay(cur)) {
                remaining--;
            }
        }
        return cur;
    }

    /** Business days in (a, b]; negative when b &lt; a. */
    public int businessDaysBetween(LocalDate a, LocalDate b) {
        if (b.isBefore(a)) {
            return -businessDaysBetween(b, a);
        }
        int count = 0;
        for (LocalDate cur = a.plusDays(1); !cur.isAfter(b); cur = cur.plusDays(1)) {
            if (isBusinessDay(cur)) {
                count++;
            }
        }
        return count;
    }

    /** The first business day strictly after d. */
    public LocalDate nextBusinessDay(LocalDate d) {
        return addBusinessDays(d, 1);
    }

    /** d itself when it is a business day, otherwise the next business day. */
    public LocalDate onOrAfter(LocalDate d) {
        return isBusinessDay(d) ? d : nextBusinessDay(d);
    }
}
