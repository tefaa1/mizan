# Integrations: test ids (screen 26, `/app/integrations`, permission `admin:connectors`)

No R1 tour step drives this screen (the tour reads `/api/outbox` through the API in its claim step). The ids are
stable for later tours and the screenshot suite.

| Test id | Element |
|---|---|
| `integrations-connectors` | the connectors section |
| `integrations-connector-<connectorId>` | one connector card (`data-kind` = `SHOPIFY_MOCK`, `COURIER_FEED_MOCK`, `FX_MOCK`) |
| `integrations-connector-mock-<connectorId>` | the "Mock provider" label of the card |
| `integrations-send-order-<connectorId>` | "Send a test order" on store connectors (`POST /mock/shopify/connectors/{id}/events`, profile `mocks`) |
| `integrations-tab-inbox`, `integrations-tab-outbox` | tabs (`?tab=outbox`) |
| `integrations-filter-status`, `integrations-filter-connector` | inbox filters (`?status=&connector=`) |
| `integrations-inbox` | webhook deliveries DataTable (offset pages, "Load more") |
| `integrations-inbox-<inboxId>` | a delivery row; Enter opens the delivery drawer |
| `integrations-status-<inboxId>` | delivery StatusChip (`data-state` = RECEIVED / PROCESSED / FAILED / DUPLICATE) |
| `integrations-replay-<inboxId>` | Replay (enabled for FAILED and PROCESSED only); in the row and in the drawer footer |
| `integrations-delivery`, `integrations-payload` | the delivery drawer and its JSON payload |
| `integrations-outbox` | e-mail outbox DataTable |
| `integrations-email-<documentId>` | an e-mail row; Enter opens the viewer |
| `integrations-email-viewer`, `integrations-email-body`, `integrations-email-attachments`, `integrations-email-download` | the message viewer (parsed `.eml` text body), attachments and the raw `.eml` download |

## Decisions

- The OpenAPI has no connector list, so connector cards are derived from the latest 200 inbox deliveries (a connector
  that never delivered is not shown). When the platform lane exposes `GET /api/connectors`, swap
  `connectorSampleQuery` for it.
- The e-mail body is read from `GET /api/documents/{id}/content` and shown as text (HTML tags stripped), never
  rendered as HTML.
