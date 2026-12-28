package app.mizan.settlement.web;

import app.mizan.settlement.ContractTerms;
import app.mizan.settlement.ProviderKind;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.UUID;

/**
 * Body of {@code PUT /api/providers/{id}/contract}: the next version of the provider's contract for the current entity.
 *
 * @param effectiveFrom first date of the version; versions after the first start on or after the business date
 * @param calendarId    business calendar; null = the entity's calendar
 * @param terms         SPEC 5.5a terms with the full rate card
 * @param reason        why the contract changes (audited)
 */
public record ContractVersionRequest(
        @NotNull ProviderKind kind,
        @NotNull LocalDate effectiveFrom,
        UUID calendarId,
        @NotNull @Valid ContractTerms terms,
        @NotBlank @Size(max = 500) String reason) {
}
