package app.mizan.payables.portal;

import java.util.UUID;

/**
 * Contract DTO of the R2 contracts phase (docs/spec/r2-contracts-notes.md); the owning lane may add members.
 */
public record PortalRequestResult(
        String kind,
        UUID id,
        String number,
        String state,
        UUID approvalRequestId) {
}
