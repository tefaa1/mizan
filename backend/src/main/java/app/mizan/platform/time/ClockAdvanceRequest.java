package app.mizan.platform.time;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

/** Moves the demo clock forward by 1 to 30 business days of the primary entity's calendar. */
public record ClockAdvanceRequest(@NotNull @Min(1) @Max(30) Integer businessDays) {
}
