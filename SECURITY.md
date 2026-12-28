# Security and privacy

Mizan is a portfolio project. Its demo holds simulated data only, and it is designed so that a real merchant could run an
audit locally without sending data anywhere. This file lists the controls that exist in the code, the tests that prove
them, and the gaps that are known. It is not a certification, and no outside party has reviewed or tested Mizan.

## Reporting a vulnerability

Please open a private security advisory on the repository hosting this code (or contact the maintainer through the
profile linked from the repository). Do not open a public issue for a vulnerability.

## Controls and the tests that prove them

The tests are in `backend/src/test/java/app/mizan`; tours are in `e2e/tours`.

| Control | How it works | Proved by |
|---|---|---|
| Tenant, entity and portal isolation | Every business table has `FORCE ROW LEVEL SECURITY`, a tenant policy, and RESTRICTIVE policies for the entity scope and the portal party that fail closed. The server connects as a role that owns nothing and cannot bypass RLS; migrations run as another role in a short-lived process ([ADR-013](docs/adr/013-tenant-entity-and-portal-isolation.md)) | `RowLevelSecurityIT` (every readable relation), `TenantIsolationIT`, `EntityIsolationIT`, `PrincipalIsolationIT`, `R2PlatformIT.portalSessionsStayInsideThePortal` |
| Sessions and CSRF | A signed JWT in an HttpOnly, SameSite cookie; a double-submit CSRF token; a session version that ends sessions when grants change | `WebSecurityIT`, `SessionTokensTest`, `SessionCookieTokenResolverTest` |
| Demo logins stay out of production | Persona and demo routes exist only with `app.auth.mode=demo`; `prod` refuses to start with them ([ADR-015](docs/adr/015-auth-modes.md)) | `AuthModeIT` |
| Accounts and step-up | PBKDF2-HMAC-SHA256 passwords (600,000 iterations) and TOTP; a fresh TOTP for run release, bank-detail approval, period reopening and money grants ([ADR-017](docs/adr/017-local-accounts-and-one-time-secrets.md)) | `TotpTest`, `R2PlatformIT.aBankChangeNeedsACallBackAStepUpApprovalAndCoolingOff`, R2a tour |
| Segregation of duties | Nobody grants themselves a role; the admin role cannot approve; a maker never approves their own document or match, also enforced by the database | `GrantsIT`, `ApprovalsIT`, `ApprovalRulesTest`, `PayablesReviewIT.whoeverLastEditedABillCannotApproveIt` |
| Payment controls | Preparer, approver and releaser are three people; grant caps hold for run release and cash payment; a vendor with a pending bank change is not paid; the call-back number is itself protected ([ADR-016](docs/adr/016-payment-controls.md)) | `PayablesReviewIT.onlyThePreparerSubmitsARunAndNeverApprovesIt`, `aReleaseAboveTheGrantsCapIsRefused`, `aCashPaymentAboveTheGrantsCapIsRefused`, `aVendorWithAPendingBankChangeIsNotPaid` |
| Ledger integrity | Balance, append-only postings, closed periods and one live journal per event are database rules; `GET /api/invariants` re-checks them | `LedgerInvariantsIT` (sabotages a scratch copy), `ConcurrencyIT` |
| Audit log | Append-only, written in the change's own transaction, hash-chained afterwards, verifiable on the audit page | `AuditLogIT`, R2b tour |
| Inbound webhooks | HMAC-SHA256 over the raw body, a timestamp tolerance, deduplication, a size limit and a rate limit; stored payloads are masked | `WebhookIT`, `WebhookSignaturesTest`, `WebhookBodyLimitFilterTest`, `WebhookRateLimiterTest`, `WebhookRedactionIT` |
| Files | 25 MB cap, content sniffing, zip-bomb limits, XML parsers without external entities, escaping of formulas in every CSV export | `HardeningTest`, `DocumentsIT`, `CsvSafeTest` |
| Images | JPEG and PNG are measured, then re-encoded without metadata; GIF and WEBP are refused, and an empty receipt is no receipt | `ImageScrubberTest`, `DocumentsIT.refusesImagesItCannotStrip`, `PayablesReviewIT.anEmptyReceiptPartIsNoReceipt` |
| Encryption of personal and secret values | AES-GCM with a key id per row for connector secrets, customer names, phones and IBANs; HMAC blind indexes for matching | `PiiTest`, `ConnectorSecretsTest` |
| Errors | problem+json with stable codes; database messages never reach a client | `ProblemDetailsTest`, `SqlStateProblemsTest` |
| AI is optional | `app.ai.mode` is `off` by default: no AI bean or route exists. A tenant admin must also switch it on ([ADR-014](docs/adr/014-ai-switch-and-tenant-flag.md)) | `AiOffIT`, `AiBoundaryArchitectureTest`, all five tours with AI off and zero `ai_call` rows |
| Personal data and models | Names, phones and account numbers are masked by content before a prompt is built; the gateway scans the prompt again and refuses the call ([ADR-021](docs/adr/021-what-leaves-for-the-model.md)) | `PiiDetectorTest`, `TemplateDraftPromptTest`, `ClaudeRequestShapeTest.personalDataNeverReachesTheServer`, `AiGatewayIT.personalDataStopsTheCall` |
| AI output has no authority | Closed schemas, deterministic validators, quotes checked against the source, a second person's approval | `MatchSuggestionRulesTest`, `MatchSuggestionMockIT`, `TemplateDraftMockIT`, `AiBoundaryArchitectureTest.theFeaturePackagesNeverTouchTheLedger` |
| AI spend | Monthly budgets per tenant, use case and deployment; a call of unknown cost is charged at an upper bound ([ADR-019](docs/adr/019-ai-cost-and-budgets.md)); a call is not repeated after a crash ([ADR-020](docs/adr/020-long-calls-in-jobs.md)) | `AiGatewayIT`, `ClaudeRequestShapeTest`, `MatchSuggestionMockIT.aRunThatIsDeliveredAgainDoesNotAskTheModelTwice` |
| Traces | The event stream announces a trace event without its text; the text is read through the entity-scoped GET | `AiGatewayIT.theEventStreamCarriesNoTraceText` |
| Secrets | None in code, configuration, fixtures or images; the values in `compose.yaml` are labelled local demo values | `scripts/secret-scan.sh` |
| No money movement | Every bank, courier, store and tax connection is an in-process mock; a person uploads payment files | By design: no such client exists in the code |

## Known gaps

- **Names in free text.** The masking finds phones, e-mail addresses, account and card numbers by pattern. A person's name
  in a sheet with at most two cells per row, in a line above the table, or inside a bank narration without such a number
  is not recognized and would be sent to a model in `live` mode.
- **The live AI path has never run.** The adapter is tested against a local fake server only.
- **`prod` mode is lightly exercised.** No test walks an invitation and first login end to end. The demo stack runs in
  `demo` mode.
- **Invitation links lie in a file** on the server until an operator passes them on (ADR-017).
- **One instance.** Rate limits are counted in the memory of one process.
- **Keys.** Encryption keys come from the environment. Rows carry a key id, but there is no rotation job and no key
  management service.
- **The audit chain is anchored inside the same database.** It shows an edited or deleted row, not a rewrite of the whole
  chain by somebody who owns the database.
- **No** malware scan of uploads, dependency audit in CI, penetration test, or outside review.

## Privacy

- Customer data in an e-commerce merchant's files is personal data under Egypt's Personal Data Protection Law (Law 151
  of 2020) and Saudi Arabia's Personal Data Protection Law. Mizan minimizes what it keeps (names and phones encrypted,
  used only for matching through blind indexes) and supports a local audit mode (`docker compose up`; with AI off or on
  replayed fixtures, nothing leaves the machine).
- With `live` AI, masked excerpts of files and bank narrations go to the model provider. That needs the client's consent;
  see `docs/HUMAN_TASKS.md`.
- The hosted demo is meant for synthetic files only, and its sandboxes are deleted after 24 hours of inactivity.
- Retention periods for documents and the audit log are per-country-pack configuration marked "verify"; this document
  makes no legal claim about them. Whether a client's statutory records must be kept in Arabic is checked per client.
