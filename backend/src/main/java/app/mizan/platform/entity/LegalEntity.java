package app.mizan.platform.entity;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/**
 * A legal entity of the tenant ({@code legal_entity}).
 *
 * @param countryPack        {@code EG} or {@code KSA}: tax codes, calendars and formats of the country
 * @param functionalCurrency ISO 4217 code amounts of this entity are kept in
 * @param timeZone           IANA zone of the entity's business dates, e.g. {@code Africa/Cairo}
 * @param calendarId         the entity's business calendar ({@code business_calendar.id})
 * @param cutOverDate        first day Mizan records (go-live); earlier activity arrives as opening balances
 * @param openingPeriodEnd   last day of the opening period (the day before the cut-over)
 * @param settings           typed JSON owned by the modules (dimensions, numbering prefixes, ...)
 * @param version            optimistic concurrency version
 */
public record LegalEntity(
        UUID id,
        String code,
        String nameEn,
        String nameAr,
        String countryPack,
        EntityMode mode,
        String functionalCurrency,
        String timeZone,
        UUID calendarId,
        LocalDate cutOverDate,
        LocalDate openingPeriodEnd,
        GoLiveState goLiveState,
        JsonNode settings,
        int version) {

    /** {@link #timeZone()} as a {@link ZoneId}. */
    public ZoneId zoneId() {
        return ZoneId.of(timeZone);
    }
}
