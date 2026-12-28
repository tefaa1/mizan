package app.mizan.tax;

import java.time.LocalDate;
import java.util.UUID;

/**
 * Payload of {@code FeeInvoiceEvidenced} (r2b 4.2).
 *
 * <p>Contract record of the R2 contracts phase (docs/spec/r2-contracts-notes.md): members may be added, never
 * renamed or removed.
 */
public record FeeInvoiceEvidenced(
        UUID documentId,
        String externalUuid,
        String internalId,
        UUID providerPartyId,
        String providerCode,
        String feeinvKey,
        LocalDate issuedOn,
        long documentNetMinor,
        long documentVatMinor,
        long statementsNetMinor,
        long statementsVatMinor,
        long pendingVatMinor) {
}
