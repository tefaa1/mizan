package app.mizan.platform.users;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * A role grant ({@code role_grant}) as the users screen shows it.
 *
 * @param permissions      the role's permissions (wire form), for the grant dialog's preview
 * @param entityIds        null: every legal entity of the tenant
 * @param amountCapMinor   the delegation's amount cap in the entity's functional currency, if any
 * @param state            PENDING (waiting for the owner's approval), ACTIVE or REVOKED
 * @param approvalRequestId the ROLE_GRANT approval of a PENDING grant
 */
public record RoleGrantDto(UUID id, UUID userId, String role, List<String> permissions, List<UUID> entityIds,
        LocalDate validFrom, LocalDate validTo, Long amountCapMinor, UUID grantedBy, String grantedByName, String state,
        UUID approvalRequestId, Instant createdAt) {
}
