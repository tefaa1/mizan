package app.mizan.platform.time;

import java.time.LocalDate;

/**
 * The workspace clock as {@code GET /api/demo/clock} and the {@code clock} event topic report it.
 *
 * @param asOfDate        the business date
 * @param entityTimeZone  IANA zone of the primary legal entity, e.g. {@code Africa/Cairo}
 * @param nextBusinessDay the first business day after {@code asOfDate} in the primary entity's calendar
 */
public record ClockView(LocalDate asOfDate, String entityTimeZone, LocalDate nextBusinessDay) {
}
