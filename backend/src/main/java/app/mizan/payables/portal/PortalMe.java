package app.mizan.payables.portal;

import java.util.List;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/**
 * Contract DTO of the R2 contracts phase (docs/spec/r2-contracts-notes.md); the owning lane may add members.
 */
public record PortalMe(
        UUID userId,
        String displayName,
        UUID partyId,
        String partyKind,
        String partyName,
        List<String> permissions,
        boolean lineManager,
        List<JsonNode> bankAccounts,
        long openBalanceMinor,
        String currency) {
}
