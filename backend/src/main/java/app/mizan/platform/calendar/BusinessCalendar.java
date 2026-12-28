package app.mizan.platform.calendar;

import java.time.LocalDate;
import java.util.UUID;

/**
 * Business days of a legal entity (its {@code legal_entity.calendar_id}) or of any calendar of the current tenant
 * (e.g. a provider contract's calendar). Every deadline, lag, aging bucket and due date in Mizan counts business days.
 * SQL twins: {@code platform_is_business_day}, {@code platform_add_business_days},
 * {@code platform_business_days_between}, {@code platform_entity_calendar}.
 *
 * <p>Reads tenant-scoped rows: call it with the tenant bound. Calendars are cached briefly per tenant.
 */
public interface BusinessCalendar {

    /** The rules of the entity's calendar. */
    CalendarRules forEntity(UUID entityId);

    /** The rules of a calendar of the current tenant. */
    CalendarRules forCalendar(UUID calendarId);

    default boolean isBusinessDay(UUID entityId, LocalDate date) {
        return forEntity(entityId).isBusinessDay(date);
    }

    /** See {@link CalendarRules#addBusinessDays}. */
    default LocalDate addBusinessDays(UUID entityId, LocalDate date, int days) {
        return forEntity(entityId).addBusinessDays(date, days);
    }

    /** See {@link CalendarRules#businessDaysBetween}. */
    default int businessDaysBetween(UUID entityId, LocalDate from, LocalDate to) {
        return forEntity(entityId).businessDaysBetween(from, to);
    }

    /** Forgets cached calendars, after holidays or weekend days were edited (settings screen). */
    default void evictCache() {
    }
}
