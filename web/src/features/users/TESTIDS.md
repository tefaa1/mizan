# Users and role grants: test ids (screen 24, `/app/users`)

No R1 tour step uses this screen.

| Test id | Element |
|---|---|
| `users-table`, `users-row-<persona>` | user list (Enter or click opens the drawer) |
| `users-grant-<grantId>` | an open grant chip in the list (`data-state` ACTIVE / PENDING) |
| `users-drawer`, `users-grant-card-<grantId>`, `users-grant-approval-<grantId>` | the user's grants, with a link to the pending approval |
| `users-grant-role`, `users-grant-dialog`, `users-grant-form`, `users-grant-submit`, `users-grant-needs-approval` | grant a role (admin) |
| `users-revoke-<grantId>`, `users-revoke-dialog`, `users-revoke-dialog-submit` | revoke with a reason (admin) |

## Decisions (web lane)
- Only `admin:users` sees grant and revoke; the owner (`grants:approve`) sees the list read-only and decides pending
  grants in the approvals inbox. The grant's resulting `state` (ACTIVE or PENDING) decides the toast.
- Roles offered are the seven R1 roles; a role the user already holds (active or pending) is disabled.
