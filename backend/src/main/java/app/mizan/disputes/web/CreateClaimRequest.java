package app.mizan.disputes.web;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;

/**
 * Creates a DRAFT claim from OPEN exceptions of the current entity, one provider and one currency, each with a positive
 * claimable amount and a deadline not yet passed. Lines follow the order given.
 */
public record CreateClaimRequest(
        @NotEmpty @Size(max = 200) List<@NotNull UUID> exceptionIds,
        @Size(max = 2000) String note) {
}
