# Audit log: test ids (screen 25, `/app/audit`)

No R1 tour step uses this screen.

| Test id | Element |
|---|---|
| `audit-table`, `audit-row-<eventId>` | events, newest first (Enter opens the drawer) |
| `audit-action-filter`, `audit-entity-filter` | filters (URL `?actorKind=&action=&entityType=&entityId=`) |
| `audit-event-drawer` | one event with its data |
| `audit-export-csv` | CSV of the loaded rows; cells starting with `=`, `+`, `-`, `@` are escaped |

## Decisions (web lane)
- Reads `GET /api/audit-events` (SPEC name; `/api/audit` is the same endpoint) with the generated `AuditEventDto`.
