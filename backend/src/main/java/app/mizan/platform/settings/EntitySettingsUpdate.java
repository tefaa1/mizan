package app.mizan.platform.settings;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.List;
import tools.jackson.databind.JsonNode;

/**
 * {@code PUT /api/entities/{id}/settings} (If-Match: the entity's version).
 *
 * @param holidays the calendar's holidays from the day after the business date on; past holidays are kept as they are
 *                 (business days already counted must not move). Null: unchanged.
 * @param display  display preferences (a JSON object, stored under {@code settings.display}). Null: unchanged.
 */
public record EntitySettingsUpdate(@Valid @Size(max = 200) List<HolidayInput> holidays, JsonNode display,
        String mode, JsonNode payables, JsonNode expensePolicy, JsonNode commerce, String taxRegistrationNumber,
        JsonNode close, JsonNode closeTemplate, JsonNode exports, JsonNode dailyFlash) {

    /** R1 form: holidays and display only. */
    public EntitySettingsUpdate(List<HolidayInput> holidays, JsonNode display) {
        this(holidays, display, null, null, null, null, null, null, null, null, null);
    }

    public record HolidayInput(@NotNull LocalDate date, @NotNull @Size(min = 1, max = 120) String nameEn,
            @NotNull @Size(min = 1, max = 120) String nameAr) {
    }
}
