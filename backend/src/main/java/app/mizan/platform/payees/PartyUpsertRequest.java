package app.mizan.platform.payees;

import java.util.UUID;
import tools.jackson.databind.JsonNode;

/**
 * Contract DTO of the R2 contracts phase (docs/spec/r2-contracts-notes.md); the owning lane may add members.
 */
public record PartyUpsertRequest(
        String kind,
        String code,
        String nameEn,
        String nameAr,
        String taxId,
        String email,
        String phone,
        UUID userId,
        UUID managerUserId,
        JsonNode settings) {
}
