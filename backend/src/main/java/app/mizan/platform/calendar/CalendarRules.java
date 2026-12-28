package app.mizan.platform.calendar;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.Collection;
import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * The business-day rules of one calendar: weekend days and holidays. Pure Java and the exact twin of the SQL functions
 * {@code platform_is_business_day}, {@code platform_add_business_days} and {@code platform_business_days_between}
 * (BusinessCalendarIT compares them day by day).
 *
 * @param calendarId  {@code business_calendar.id} (null for ad-hoc rules in tests)
 * @param code        {@code business_calendar.code}, e.g. {@code EG}
 * @param weekendDays weekend days (Friday and Saturday in Egypt); fewer than seven
 * @param holidays    public holidays
 */
public record CalendarRules(UUID calendarId, String code, Set<DayOfWeek> weekendDays, Set<LocalDate> holidays) {

    public CalendarRules {
        Objects.requireNonNull(weekendDays, "weekendDays");
        Objects.requireNonNull(holidays, "holidays");
        weekendDays = weekendDays.isEmpty() ? Set.of() : Set.copyOf(EnumSet.copyOf(weekendDays));
        if (weekendDays.size() >= 7) {
            throw new IllegalArgumentException("A calendar needs at least one working weekday");
        }
        holidays = Set.copyOf(holidays);
    }

    /** Rules from ISO day numbers (1 = Monday .. 7 = Sunday), as stored in {@code business_calendar.weekend_days}. */
    public static CalendarRules of(UUID calendarId, String code, Collection<Integer> isoWeekendDays,
            Collection<LocalDate> holidays) {
        Set<DayOfWeek> weekend = EnumSet.noneOf(DayOfWeek.class);
        for (Integer day : isoWeekendDays) {
            weekend.add(DayOfWeek.of(day));
        }
        return new CalendarRules(calendarId, code, weekend, Set.copyOf(holidays));
    }

    /** Not a weekend day and not a holiday. */
    public boolean isBusinessDay(LocalDate date) {
        Objects.requireNonNull(date, "date");
        return !weekendDays.contains(date.getDayOfWeek()) && !holidays.contains(date);
    }

    /**
     * The {@code days}-th business day after {@code date} ({@code days > 0}) or before it ({@code days < 0});
     * {@code date} itself when {@code days == 0}, whether or not it is a business day.
     */
    public LocalDate addBusinessDays(LocalDate date, int days) {
        Objects.requireNonNull(date, "date");
        int direction = days < 0 ? -1 : 1;
        long remaining = Math.abs((long) days);
        LocalDate result = date;
        while (remaining > 0) {
            result = result.plusDays(direction);
            if (isBusinessDay(result)) {
                remaining--;
            }
        }
        return result;
    }

    /**
     * Business days in {@code (from, to]} when {@code to} is not before {@code from}; otherwise minus the business days
     * in {@code (to, from]} (SPEC 2.2), so {@code businessDaysBetween(a, b) == -businessDaysBetween(b, a)}.
     * {@code addBusinessDays(d, businessDaysBetween(d, x)) == x} for every business day {@code x} after {@code d}, and
     * before {@code d} when {@code d} itself is a business day.
     */
    public int businessDaysBetween(LocalDate from, LocalDate to) {
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        LocalDate low = from.isBefore(to) ? from : to;
        LocalDate high = from.isBefore(to) ? to : from;
        int count = 0;
        for (LocalDate day = low.plusDays(1); !day.isAfter(high); day = day.plusDays(1)) {
            if (isBusinessDay(day)) {
                count++;
            }
        }
        return to.isBefore(from) ? -count : count;
    }

    /** The first business day strictly after {@code date}. */
    public LocalDate nextBusinessDay(LocalDate date) {
        return addBusinessDays(date, 1);
    }
}
