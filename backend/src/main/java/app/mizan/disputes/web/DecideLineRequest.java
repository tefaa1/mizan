package app.mizan.disputes.web;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;

/**
 * Body of {@code POST /api/claims/{id}/lines/{exceptionId}/decision} (added in the build phase, O-1): the provider's
 * decision on one line when it answered without a response file. 0 = REJECTED, the claimed amount = ACCEPTED, anything
 * between = PARTIAL.
 *
 * @param acceptedMinor what the provider accepts, 0 to the claimed amount
 * @param reasonCode    the provider's reason code (RTS-CONFIRMED, ...), optional
 * @param decidedOn     the date of the provider's answer; today when omitted
 */
public record DecideLineRequest(
        @NotNull @PositiveOrZero Long acceptedMinor,
        @Size(max = 64) @Pattern(regexp = "[A-Za-z0-9][A-Za-z0-9._-]*") String reasonCode,
        LocalDate decidedOn) {
}
