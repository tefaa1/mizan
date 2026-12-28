package app.mizan.disputes.web;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;

/**
 * Records that the provider confirmed receipt of a claim (PRODUCT 4.3 step 4): the date (between the submission date and
 * the business date) and the provider's reference.
 */
public record AcknowledgeClaimRequest(
        @NotNull LocalDate acknowledgedOn,
        @NotBlank @Size(max = 100) @Pattern(regexp = "[^\\p{Cntrl}]+") String providerReference) {
}
