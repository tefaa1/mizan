package app.mizan.platform.party;

import java.util.UUID;
import tools.jackson.databind.JsonNode;

/**
 * A counterparty of the tenant ({@code party}): couriers and wallets, suppliers, employees, the tax authority, banks.
 * Tenant-wide, not owned by a legal entity.
 *
 * @param userId        the portal user acting for this party (employees, suppliers), if any
 * @param managerUserId the employee's manager (expense approvals, R2a), if any
 * @param settings      typed JSON owned by the modules
 * @param version       optimistic concurrency version
 */
public record Party(
        UUID id,
        PartyKind kind,
        String code,
        String nameEn,
        String nameAr,
        String taxId,
        String email,
        UUID userId,
        UUID managerUserId,
        JsonNode settings,
        int version) {
}
