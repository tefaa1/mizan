package app.mizan.platform.users;

import jakarta.validation.constraints.Size;

/** {@code POST /api/role-grants/{id}/revoke}; the reason goes into the audit trail. */
public record RevokeRoleGrant(@Size(max = 500) String reason) {
}
