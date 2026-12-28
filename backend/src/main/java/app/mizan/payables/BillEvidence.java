package app.mizan.payables;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Payload of {@code BillEvidenceReceived} and {@code BillEvidenceCancelled} (r2a 4.2): key {@code {type}:{billId}:{documentId}}.
 *
 * <p>Contract record of the R2 contracts phase (docs/spec/r2-contracts-notes.md): members may be added, never
 * renamed or removed.
 */
public record BillEvidence(
        UUID billId,
        UUID documentId,
        String externalUuid,
        LocalDate issuedOn,
        List<Line> lines) {

    /** VAT per tax code. */
    public record Line(
            String taxCode,
            long vatMinor) {
    }
}
