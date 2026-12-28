package app.mizan.tax;

import java.time.LocalDate;
import java.util.UUID;

/**
 * Job payload of {@code payables.create-draft-bill} (r2a 5.1, r2c G1).
 *
 * <p>Contract record of the R2 contracts phase (docs/spec/r2-contracts-notes.md): members may be added, never
 * renamed or removed.
 */
public record ReceivedDocumentParsed(
        UUID entityId,
        UUID documentId,
        String sourceFormat,
        String documentType,
        String status,
        UUID counterpartyPartyId,
        String issuerTaxId,
        String issuerName,
        String internalId,
        LocalDate issuedOn,
        String currency,
        ReceivedDocument document) {
}
