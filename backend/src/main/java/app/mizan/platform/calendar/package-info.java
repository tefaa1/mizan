/**
 * Business days: {@link app.mizan.platform.calendar.BusinessCalendar} (entity-aware) and
 * {@link app.mizan.platform.calendar.CalendarRules}, the pure-Java twin of the SQL functions
 * {@code platform_add_business_days} and {@code platform_business_days_between}.
 *
 * <p>Exposed to the other application modules as the named interface {@code platform-calendar}.
 */
@NamedInterface("platform-calendar")
package app.mizan.platform.calendar;

import org.springframework.modulith.NamedInterface;
