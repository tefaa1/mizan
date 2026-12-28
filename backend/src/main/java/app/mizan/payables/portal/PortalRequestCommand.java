package app.mizan.payables.portal;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/**
 * Contract DTO of the R2 contracts phase (docs/spec/r2-contracts-notes.md); the owning lane may add members.
 */
public record PortalRequestCommand(
        String kind,
        String purpose,
        Long amountMinor,
        String currency,
        LocalDate neededBy,
        UUID replacesClaimId,
        LocalDate billDate,
        String vendorInvoiceNumber,
        List<JsonNode> lines,
        JsonNode bankAccount,
        UUID advancePaymentId,
        String description,
        Long netMinor,
        Long vatMinor) {
}
