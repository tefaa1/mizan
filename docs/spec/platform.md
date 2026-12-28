# Platform (module `platform`, schema `public`): what the modules build on

Lane P1 (platform core, sections 1-10) and lane P2 (platform services, sections 11-21) delivered this; the business
modules code against the API below. `docs/SPEC.md` sections 2, 3 and 5.1 are the contract. This file records what
exists, how to use it, and the decisions the platform lanes took where the SPEC left room (section 22).

## 1. Migrations

| File | Content |
|---|---|
| `V0_1__extensions.sql` | `pg_trgm` (skeleton baseline) |
| `V1__platform.sql` | roles `mizan_app` and `mizan_cloner`, default privileges, `tenant`, `platform_enable_rls`, `remap_id`, the clone registry and functions, `app_user`, `role_grant`, `audit_event`, `work_item` |
| `V2__platform_seed.sql` | the SEED tenant, its 9 personas, the system user and the 7 back-office role grants |
| `V3__platform_hardening.sql` | `platform_touch_tenant`, `platform_advance_business_days`, `work_item.lease_id`, `app_user.session_version`; `tenant` becomes read-only for `mizan_app` |
| `V4__platform_entities.sql` | entity scope, business calendars and their functions, `legal_entity`, `party`, approvals, `idempotency_key`, `connector`, `webhook_inbox`, `document_blob`, `document`, the clone steps of these tables |
| `V5__platform_seed_entities.sql` | the seed's Egyptian calendar 2026-2027, entity EG01 (primary), 10 parties, 7 approval policies |
| `V6__platform_services.sql` | `mizan_cloner` gets LOGIN + password (placeholder `cloner_db_password`) and becomes the only role with EXECUTE on `platform_clone_tenant` / `platform_delete_tenant` (revoked from `mizan_app`); pool state `RETIRED`, `platform_pool_add_sandbox`, `platform_pool_retire_warm`, `platform_claim_sandbox`, `platform_retire_sandbox`; `platform_connector_tenant`; `platform_purge_idempotency_keys`; `platform_put_blob` (re-declared: refreshes a re-stored blob) and `platform_purge_orphan_blobs` |
| `V7__platform_seed_connectors.sql` | the seed's two mock connectors SAHRA-STORE (`SHOPIFY_MOCK`) and COURIER-FEED (`COURIER_FEED_MOCK`), without secrets (generated on first use) |
| `V8__platform_review_hardening.sql` | (R1 build) `platform_principal_kind()`, `platform_portal_party_id()`, `platform_portal_user_id()`; the owner-only registry `platform_portal_table` and `platform_enable_portal_fence(regclass, party_column, user_column)`; `GRANT TEMPORARY ON DATABASE` to `mizan_app` (intake's COPY staging); `webhook_inbox.payload_redacted_at`, `platform_redact_webhook_payloads(interval)` and the re-declared webhook clone step |

V9 and V160-V169 are free for the platform (R2 seeds). Module ranges: `docs/spec/lanes.md`.

## 2. Recipe for a module table

```sql
create table ledger.journal (
    id        uuid primary key,
    tenant_id uuid not null references tenant (id) on delete cascade,   -- FKs between business tables: NO ACTION
    entity_id uuid not null references legal_entity (id),               -- entity-owned tables only
    ...
);
select platform_enable_rls('ledger.journal');          -- FORCE RLS + policy tenant_isolation
select platform_enable_entity_rls('ledger.journal');   -- RESTRICTIVE policy entity_scope (after platform_enable_rls)
```

- A module schema needs `grant usage on schema <s> to mizan_app` and its own
  `alter default privileges in schema <s> grant select, insert, update, delete on tables to mizan_app` (V1's default
  privileges cover `public` only).
- `RowLevelSecurityIT` enumerates every relation `mizan_app` can SELECT, in every schema, and fails on: a table or
  partition without FORCE RLS, `tenant_id` or the `tenant_isolation` policy; a table with `entity_id` without the
  restrictive `entity_scope` policy; any extra permissive policy; a view without `security_invoker=true`; a readable
  materialized view or foreign table. Exceptions (with reasons, also in the artifact): `public.tenant` (read-only to
  the app role) and `public.work_item` (the cross-tenant queue). It writes `target/artifacts/rls-coverage.json`
  (`readable` by kind, `covered`, `entityScoped`, `exceptions`, `uncovered`, `relations`). A second test binds a fresh
  tenant with each principal kind and other tenants' entity ids, and requires every covered relation to be empty.
- A nullable `entity_id` (tenant-wide rows) lets rows with `entity_id is null` through the entity policy.

## 3. Tenancy, entity scope, principal kind

- `TenantContext` (ScopedValue) binds a tenant. `EntityScope.runAs/callAs(tenant, PrincipalKind, entityIds, work)`
  binds tenant, principal kind and entity scope together; `EntityScope.runWithAll/callWithAll(tenant, work)` binds
  `SYSTEM` with all entities of the tenant (`EntityScope.allOf`, cached 60 s, `evictAll(tenant)` after creating an
  entity). `EntityScope.current()` / `principalKind()` / `contains(id)` read it.
- `TenantAwareJpaTransactionManager` sets `app.tenant_id`, `app.entity_ids` (`{id1,id2}`) and `app.principal_kind`
  (`staff`, `system`, `portal`) with one `set_config(..., true)` statement at transaction begin, only when a tenant is
  bound. Without an entity scope binding the transaction gets `{}` and no principal kind: tenant rows are visible,
  entity-owned rows are not (fail closed).
- Web requests: `TenantSessionFilter` binds `STAFF` with the session's `ents` claim. Jobs: `JobRunner` binds `SYSTEM`
  with all entities of the job's tenant; the MDC correlation id is the job id. Seed builders and startup work: use
  `EntityScope.runWithAll`.
- Writing an entity-owned row (including an audit event with a legal entity) requires the entity in scope: the
  entity policy has a WITH CHECK. A tenant-only binding (`TenantContext.runAs`) cannot write entity-owned rows.
- `ents` is computed when the session token is issued (all entities of the tenant when any valid grant has
  `entity_ids` null, else the union of the grants' lists). An entity created later needs a new sign-in.
- `EntityContext.requireEntityId()`: the `X-Mizan-Entity` header (must be a UUID: else 400 `invalid_entity`; must be
  in scope: else 403 `entity_out_of_scope`), else the tenant's primary entity when in scope, else the first entity of
  the scope (the SPEC names only the primary entity; the fallback keeps a user scoped to a non-primary entity
  working). An empty scope gives 403 `entity_out_of_scope`. `requireEntity()` returns the `LegalEntity`.
- `LegalEntities`: `find`, `primary` (409 `no_primary_entity`), `list` (all entities of the tenant, by code;
  `legal_entity` has tenant RLS only), `setGoLiveState(id, expected, next)`: compare-and-set in the caller's
  transaction, version bumped, audited as `entity.golive_state_changed` (data `from`, `to`); 403
  `entity_out_of_scope` outside the scope, 404 for an unknown entity, 409 `golive_state_changed` with member
  `currentState` when the state moved on.
- `@RequiresMode` (section 14) and `@Idempotent` (section 13) are enforced by interceptors since P2.
- `Parties`: `find`, `findByCode`, `list(kind)` (`null` = all kinds). `party` has tenant RLS only.
- (R1 build, ADR-013) The begin statement sets five settings at once: `app.tenant_id`, `app.entity_ids`,
  `app.principal_kind`, `app.party_id`, `app.user_id` (the last two empty unless a portal binding carries them), so
  nothing of an earlier binding survives. `EntityScope.transactionSettings()` returns them
  (`settingsForTransaction()` stays, deprecated). Portal sessions (R2a) bind through
  `EntityScope.runAsPortal/callAsPortal(tenant, entityIds, partyId, userId, work)`; a `PORTAL` binding through
  `runAs` has no party and sees nothing on fenced tables. Test helper: `TestTenants.inPortal(...)`.
- **Portal fence**: `select platform_enable_portal_fence('<schema>.<table>', '<party column or null>',
  '<user column or null>')` (owner only, after `platform_enable_rls`; the columns must be uuid) adds the RESTRICTIVE
  policy `portal_fence` for all commands: `staff`/`system` pass, `portal` sees and writes only rows whose party column
  equals `app.party_id` or whose user column equals `app.user_id`, anything else sees nothing. It registers the table
  in `platform_portal_table`; `PrincipalIsolationIT` fails when a registered table lacks the fence (pg_policies).
  No R1 table is fenced (portal tables arrive in R2a).

## 4. Business date, calendars, clock

- `AppClock` (interface): `today()` is the tenant's `as_of_date` (business SQL binds it as `:today`), `instant()` is
  wall-clock time (`Clock`), `zone()` is the primary entity's time zone. Cached per tenant (TTL from `ClockProperties`),
  evicted when the clock moves. Without a primary entity: the default zone.
- `BusinessCalendar`: `forEntity(entityId)`, `forCalendar(calendarId)` return `CalendarRules` (pure Java, cached 60 s
  per tenant); default methods `isBusinessDay`, `addBusinessDays`, `businessDaysBetween` per entity. Needs a bound
  tenant; an unknown or other tenant's calendar gives `IllegalArgumentException`.
- SQL twins (STABLE, SECURITY INVOKER, so RLS applies): `platform_is_business_day(calendar, d)`,
  `platform_add_business_days(calendar, d, n)` (d itself for n = 0), `platform_business_days_between(calendar, a, b)`
  (business days in (a, b], minus those in (b, a] when b < a), `platform_entity_calendar(entity)`. Unknown calendar:
  SQLSTATE P0002. `BusinessCalendarIT` compares Java and SQL on every day of 2026-2027 for n in -5..5.
- Build date series with date arithmetic (`date '...' + generate_series(0, n)`), never a `timestamptz` series:
  the JDBC session time zone is the JVM's, and daylight saving time in Egypt starts at midnight (a day goes missing).
- The seed's calendar `EG`: weekend Friday and Saturday (ISO 5, 6), the 2026 and 2027 Egyptian public holidays
  (`verify_note` says the lunar dates are estimates). The seed's `as_of_date` is 2026-12-02 (a Wednesday).
- `platform_advance_business_days(tenant, n)` (SECURITY DEFINER) returns `(previous_date, new_date)`; only the bound
  tenant, only SANDBOX, n in 1..30, using the primary entity's calendar. Errors: 22004 nulls, 22023 range, 42501 other
  tenant or not SANDBOX, P0002 missing tenant, 55000 no primary entity.
- `GET /api/demo/clock` returns `{asOfDate, entityTimeZone, nextBusinessDay}`; `POST /api/demo/clock/advance
  {businessDays}` (`demo:clock`) answers the same view after moving the date, audits `demo.clock_advanced`
  (`from`, `to`, `businessDays`), publishes `clock.changed` on SSE topic `clock` and enqueues
  `platform.clock-advanced {from, to}`. That job calls every `ClockAdvanceListener` bean (ordered) inside one
  transaction bound as `SYSTEM` with all entities. Errors: 409 `not_a_sandbox`, 404, 409 `no_primary_entity`,
  400 `invalid_business_days` / validation on `businessDays`. The Sanf time-warp endpoint and the tenant setting
  `time_offset_seconds` are gone.

## 5. Money and text

- `Money(long minor, String currency)`: exact arithmetic (`ArithmeticException` on overflow,
  `IllegalArgumentException` on mixed currencies), `ofMajor(BigDecimal, currency, RoundingMode)`, `toMajor()`,
  `format()` (`1,250.50 EGP`, for logs and summaries only). JSON: `{"minor": ..., "currency": ...}`.
  `Currencies`: EGP, SAR, AED, USD, EUR, GBP (2 digits), KWD, BHD, OMR (3 digits).
- `Allocation.largestRemainder(total, weights)`: Hamilton allocation, ties to the lower index, a negative total
  mirrors the positive split, zero weights get nothing, never loses or invents a unit.
- `ArabicText`: `canonicalize` (stored form: NFKC, bidi marks and no-break spaces stripped, Arabic digits to ASCII),
  `normalizeForMatch` (comparison key: alef, yaa and taa marbuta forms unified, diacritics and tatweel removed, lower
  case, single spaces), `parseDecimal` (Arabic and ASCII separators, trailing minus, U+2212).

## 6. Audit, correlation, problems

- `AuditLog.record(action, entityType, entityId, summary, data)` (and with an explicit `Actor`) writes a tenant-wide
  event; `recordForEntity(legalEntityId, ...)` writes it for a legal entity (the entity must be in scope). The Java
  names "entityType/entityId" mean the subject: columns `subject_type`, `subject_id`. Each event stores `actor_role`
  (the session's roles, comma separated) and `correlation_id`. `audit_event` is append-only for `mizan_app`
  (UPDATE/DELETE revoked). Columns `created_xid`, `chain_seq`, `prev_hash`, `hash` are reserved for the R2 hash chain.
- `Actor`: `human(userId[, role])`, `rule()`, `ai()`, `system()`.
- `CorrelationIdFilter` accepts an `X-Correlation-Id` header that is a UUID (else a new one), echoes it and puts it in
  the MDC; `Correlation.current()` reads it. Jobs use the job id.
- `GET /api/audit-events` (alias `/api/audit`, `audit:read`): the DTO keeps `entityType`/`entityId` (the subject) and
  adds `legalEntityId`, `actorRole`, `correlationId`. Entity-owned events are filtered by the session's scope (RLS).
- `DomainException(code, message, status[, properties])` and `DomainException(type, code, ...)` render as
  problem+json; `Problems.notImplemented([detail])` gives 501 `not_implemented` for contract stubs.
- `SqlStateProblems` maps MZ001-MZ009 (SPEC 2.5) to 409 problems with type `/problems/<slug>` and whitelisted members
  from the trigger's JSON `detail`; the database message is never echoed. Named constraints mapped the same way:
  `open_item_side_check`, `journal_reverses_journal_id_key`, `exception_item_recovered_check`, and the platform's
  `role_grant_no_self_grant` (rule `self_grant`) and `approval_policy_no_self_approval` (rule
  `policy_self_approval`), both `segregation_of_duties`. Raise custom errors as
  `raise exception '...' using errcode = 'MZ004', detail = json_build_object('rule', '...')::text`.
  The PostgreSQL driver is read reflectively (it stays a runtime dependency).

## 7. Jobs

- `JobQueue` (interface, bean `JdbcJobQueue`): `enqueue(type, payload[, runAt[, maxAttempts]])` and
  `Optional<UUID> enqueueOnce(type, dedupeKey, payload)`. Both join the caller's transaction (a rolled-back job never
  existed) and wake the runner after commit. The table is `work_item` (renamed from Sanf's `job`).
- `enqueueOnce` stores `dedupe_key = <tenant id or "system">|<key>` under the partial unique index
  `(type, dedupe_key) where status in ('READY','RUNNING')`: it returns empty while an identical job is READY or
  RUNNING. A RUNNING job also suppresses, so a drain handler must loop until its work is empty (work arriving after
  the handler's last read needs the next trigger).
- `JobHandler`: `type()`, `handle(JsonNode payload)`, in a transaction bound to the job's tenant, `SYSTEM`, all its
  entities. Failures retry with exponential backoff until DEAD. `GET/POST /api/admin/jobs...` need `admin:settings`.

## 8. Security, roles, sessions

- `Permission` (wire `module:action`, `module()`, `isApproval()`), `Role` (7 back-office roles, `key()` lower case,
  `permissions()`), `Permissions` (string constants for `@PreAuthorize`), exactly the table of SPEC 3.4 (`RolesTest`
  encodes the table). The admin role holds no approval permission (checked at class load and by the test); only the
  admin role holds `demo:clock`. `platform:admin` no longer exists: admin endpoints use `admin:settings`.
- `role_grant(user_id, role, entity_ids null = every entity, valid_from, valid_to, amount_cap_minor, granted_by,
  state, approval_request_id)`: a session's roles are those of ACTIVE grants valid on the tenant's business date.
  `granted_by <> user_id` (constraint `role_grant_no_self_grant`).
- Session JWT claims: `sub`, `tid`, `persona`, `roles`, `perms`, `ents`, `aud` = `backoffice`, `sv`. The decoder
  rejects a token without `roles`, `perms` or `ents`, or for another audience.
- `CurrentUser`: `isAuthenticated()`, `userId()`, `personaKey()`, `has(Permission)`, `roles()`, `entityIds()`.
- Personas: `app` is `backoffice` (7, can sign in) or `portal` (employee, supplier: listed with `available: false`;
  sign-in answers 400 `persona_unavailable` until R2a). `GET /api/auth/me` adds `roles`, `entities` (the session's
  scope) and `tenant.asOfDate` / `tenant.primaryEntityId`.

## 9. Sandboxes and the clone registry

- `platform_clone_tenant(seed, target, name)` copies a SEED tenant into a new SANDBOX tenant (same `as_of_date`,
  `ai_enabled`, `settings`; `seed_tenant_id` = the seed; `primary_entity_id` remapped after the steps) by running
  every `tenant_clone_step.clone_fn(seed, target)` in `ordinal` order as the owner (RLS bypassed). Ids are remapped
  with `remap_id(old, target) = md5(old || target)::uuid` (Java twin `Ids.remap`), so foreign keys need no lookup
  and two sandboxes never collide. `platform_delete_tenant(target)` deletes a SANDBOX with everything it owns.
- Ordinals: platform 0-999 (`0` app_user, `100` business_calendar, `110` legal_entity, `120` party, `130`
  approval_policy, `140` approval_request, `150` approval_decision, `160` role_grant, `170` connector, `180`
  webhook_inbox, `190` document, `900` audit_event); each module 100 x the start of its Flyway range (ledger
  1000-1999, postingrules 2000-2499, tax 2500-2999, commerce 3000-3999, intake 4000-4999, settlement 5000-5999,
  banking 6000-6999, disputes 7000-7999, ...). Not cloned: `idempotency_key`, `work_item` (a sandbox starts with an
  empty queue), `document_blob` (shared by content hash). A module step:

```sql
create function clone_ledger_journal(seed uuid, target uuid) returns void language plpgsql
    set search_path = public, pg_temp as $fn$
begin
    insert into ledger.journal (id, tenant_id, entity_id, ...)
    select remap_id(j.id, target), target, remap_id(j.entity_id, target), ... from ledger.journal j
    where j.tenant_id = seed;
end $fn$;
revoke execute on function clone_ledger_journal(uuid, uuid) from public;
insert into tenant_clone_step (ordinal, module, clone_fn) values (1000, 'ledger', 'clone_ledger_journal');
```

- Uuid subject ids are remapped like every id (`audit_event.subject_id` when it is a uuid; the seed tenant id becomes
  the sandbox id). Since V6 only `mizan_cloner` (the pool worker's own DataSource, section 16) may execute the clone
  and delete functions: `mizan_app` gets 42501 (`RequestThreadsCannotCloneIT`). Tests that clone or delete a tenant
  use `TestcontainersConfiguration.clonerJdbc()` (or `ownerJdbc()`), never the application's `JdbcClient`.

## 10. Seed ids (V2, V5)

| What | Id |
|---|---|
| SEED tenant | `00000000-0000-0000-0000-000000000001` |
| calendar EG | `00000000-0000-0000-0001-000000000001` |
| users (persona NN; 10 = system, inactive) | `00000000-0000-0000-0002-0000000000NN` |
| role grants | `00000000-0000-0000-0003-0000000000NN` (personas 01-07; the auditor's runs 2026-11-01..2027-06-30) |
| legal entity EG01 (primary, FINANCE_OPS, EGP, Africa/Cairo) | `00000000-0000-0000-0004-000000000001` |
| parties SWIFT, NILE, SHIPHUB, LOTUS, CANAL / PCB, DTB / ETA / EMP-YKAMEL / DELTA-PKG | `...0005-000000000001..05` / `..11, 12` / `..21` / `..31` / `..41` |
| approval policies MATCH, WRITE_OFF, GO_LIVE, SPOT_CHECK, STATEMENT_REVISION, ROLE_GRANT, LUMP_SUM_ALLOCATION | `00000000-0000-0000-0006-00000000000{1..7}` |

Personas: 01 owner Laila Farouk, 02 finance_manager Tarek Mansour, 03 accountant Nadia Helmy, 04 analyst Amir Saleh,
05 treasurer Rania Gaber, 06 auditor Hossam Fikry, 07 admin Dina Wahba, 08 employee Youssef Kamel (portal),
09 supplier Mahmoud Ezz (portal).

## 11. Approvals (PRODUCT 8.2, SPEC 3.1)

- `Approvals` (bean `ApprovalService`, joins the caller's transaction, every step audited): `open(OpenApproval)` opens
  a request or, when the amount is at or below the policy's `autoApproveCeilingMinor`, approves it at once (actor
  `rule`, `approval.auto_approved`, then `onApproved` in the same transaction); `openForReview` never auto-approves
  (a person's own proposal always needs a checker); `cancel(requestId, reason)`; `findPending(subjectType, subjectId)`.
  Errors: 409 `approval_pending` (one PENDING request per subject), 409 `no_active_policy`.
- Policy rules (`approval_policy.rules`, `ApprovalRules`): `{"levels":[{"level":1,"permission":"writeoffs:approve",
  "maxAmountMinor":500000},{"level":2,"permission":"approvals:final"}],"autoApproveCeilingMinor":...}`. Level 1
  always applies; level n+1 applies when the amount exceeds level n's maximum; without an amount only level 1. The
  active policy version on the business date is copied into the request (`policy_id`, `policy_version`).
- `ApprovalSubjectHandler` (module SPI, one bean per subject type): `subjectType()`, `defaultPermission()`,
  `beforeDecision(request, decider, decision)` (throw a `DomainException` to veto),
  `onApproved(request, finalApprover)`, `onRejected(request, decider, reason)`, all in the decision's transaction.
  Subject type names: `ApprovalSubjectTypes`.
- Deciding: the maker never decides (409 `maker_cannot_decide`, also the MZ004 guard), one decision per person per
  request (409 `one_decision_per_person`), the level's permission must come from a valid ACTIVE grant on the business
  date covering the request's entity and amount (`UserGrants`, the source of record; JWT claims are not trusted for
  this; else 403 `missing_permission`), a rejection needs a reason (400 `reason_required`), only PENDING requests
  (409 `approval_not_pending`).
- Endpoints: `GET /api/approval-requests` (`approvals:read`; `state`, `subjectType`, `mine=true` = PENDING requests the
  caller may decide now, `page`, `size`), `GET /api/approval-requests/{id}` (ETag = version),
  `POST /api/approval-requests/{id}/decisions {decision: APPROVE|REJECT, reason}` with `If-Match` (428
  `if_match_required`, 412 `stale_version` with `currentVersion`; answers the request with its new ETag).
- SSE topic `approvals`: `approval.requested`, `approval.level_approved`, `approval.approved`, `approval.rejected`,
  `approval.cancelled`.

## 12. Documents, outbox, sample files (PRODUCT 8.5)

- `Documents`: `store(NewDocument, bytes)` (25 MB cap: 413 `document_too_large`; content sniffing: 415
  `content_type_mismatch` / `unsupported_content_type`, CSV declared as Excel is accepted, executables never; file
  names lose any path and are cut to 200 characters; `subjectKey` unique per tenant: 409 `duplicate`;
  `document.stored` audited), `read(id)` (RLS: another tenant's or out-of-scope document is 404),
  `findBySubjectKey(key)`. Bytes are stored once per SHA-256 in `document_blob` through `platform_put_blob`.
- `GET /api/documents/{id}/content`: `Content-Disposition: attachment; filename*=UTF-8''...`,
  `X-Content-Type-Options: nosniff`, `Content-Security-Policy: sandbox`.
- Blob garbage collection: the sandbox purge (section 16) deletes, as `mizan_cloner`, the blobs no document of any
  tenant references when last stored longer ago than `app.demo.purge.blob-grace` (default 1 h, at least 10 min).
- `Outbox.queueEmail(EmailMessage)`: stores the message as an `EMAIL` document (`.eml`, header injection stripped)
  and enqueues `platform.send-email`, which marks it SENT (simulated delivery, `email.sent` audited).
  `GET /api/outbox` lists the tenant's e-mails, newest first (RLS filters entity-owned ones by scope).
- `GET /api/demo/files`, `GET /api/demo/files/{name}`: the `SAMPLE` documents the seed builder stored in the caller's
  sandbox (metadata `description`, `tourStep`); 404 `not_found` for an unknown name.

## 13. Idempotency (SPEC 2.4)

- `@Idempotent(scope = "")` on a handler method: `Idempotency-Key` header required (400 `idempotency_key_required`;
  over 255 characters 400 `invalid_idempotency_key`). Keys are per tenant, user and scope (default: method and route
  pattern). The fingerprint is the SHA-256 of method, path, query and body; of a multipart request every part's name,
  file name, type and bytes, and every field.
- The first request reserves the key (committed before the handler runs); its response (status, content type,
  Location, body bytes) is stored after it completes. Same key and request: the stored response is replayed
  byte-for-byte with `Idempotent-Replayed: true`. Same key, other request: 422 `idempotency_key_reused`. A duplicate
  arriving while the first still runs waits up to `app.idempotency.wait-for-concurrent` (5 s), then 409
  `idempotency_request_in_progress` with `Retry-After: 1`. 5xx responses and exceptions are not stored (the key can be
  retried); a reservation abandoned for 5 minutes is taken over. Keys are purged after 24 h (hourly,
  `platform_purge_idempotency_keys`).

## 14. Module flags (SPEC 2.8)

- `@RequiresMode(EntityMode.X)` on a controller class or method: when the current entity (`EntityContext`) is in
  another mode, the API answers 404 `not_found` exactly as for an unknown route. Authentication still comes first
  (401 for anonymous callers). `ModuleFlagsIT` switches an entity between FINANCE_OPS and BOOKS.

## 15. Webhooks and connectors (PRODUCT 6, SPEC 2)

- `Connectors`: `create(kind, code, name, config)`, `find`, `findByCode`, `list`, `sign(connectorId, eventId, topic,
  body)` (the headers a provider would send; generates the secret first when a seeded connector has none,
  `connector.secret_generated`). Kinds `SHOPIFY_MOCK`, `COURIER_FEED_MOCK`, `FX_MOCK`; states ACTIVE, PAUSED, DISABLED.
  Secrets: 32 random bytes, AES-256-GCM under `MIZAN_DATA_KEY` (AAD = key id, `secret_key_id` per row), never listed.
- `POST /api/webhooks/{connectorId}` (no session; CSRF exempt): headers `x-mizan-event-id`, `x-mizan-topic`,
  `x-mizan-timestamp` (epoch seconds), `x-mizan-hmac-sha256` = base64 HMAC-SHA256 with the connector's secret over
  `<timestamp>\n<eventId>\n<topic>\n` followed by the raw body. Checked before the body is parsed: 413
  `payload_too_large` (1 MB), 400 `invalid_webhook` (`missingHeaders`), 401 `invalid_signature`, 401
  `stale_timestamp` (more than 5 min off), 400 `invalid_payload` (not a JSON object), 404 unknown connector, 409
  `connector_inactive`, 429 `rate_limited` (300 per minute per connector, `Retry-After`). Bad signatures store
  nothing. A new event: raw payload stored as RECEIVED, 202 `{inboxId, status: RECEIVED}`, job
  `platform.process-webhook`. A repeated event id: a DUPLICATE row (`<eventId>#dup-<rowId>`), 200
  `{status: DUPLICATE, originalInboxId}`, nothing processed (also under parallel deliveries).
- Processing: `WebhookProcessor` beans (module SPI: `connectorKind()`, `topics()`, `process(WebhookEnvelope)`, must be
  idempotent) run in the job's transaction with the tenant and all entities bound; topics nobody handles become
  PROCESSED. One delivery of a connector at a time, in arrival order (`received_at`, id): a job applies the
  connector's oldest RECEIVED row (its own unless an earlier one waits). A failure rolls back, records FAILED with the
  error and attempt count and retries that row with backoff; later deliveries do not wait for it.
- `GET /api/webhook-inbox` (`admin:connectors`; `status`, `connectorId`, paging) is the replay view;
  `POST /api/webhook-inbox/{id}/replay` (FAILED or PROCESSED rows; else 409 `webhook_not_replayable`) sets it RECEIVED
  again, enqueues processing and audits `webhook.replayed`.
- Profile `mocks`: `POST /mock/shopify/connectors/{connectorId}/events {topic?, eventId?, payload?}` (session with
  `admin:connectors` + CSRF, caller's tenant only) signs and delivers a Shopify-shaped COD order through the same
  intake; send the same `eventId` twice to see deduplication. Hidden from the OpenAPI contract.

## 16. Demo sandboxes: warm pool, login, reset, purge (SPEC 3.5)

- `SandboxCloner` is the pool worker's own Hikari pool (max 3) as `mizan_cloner` (`app.demo.cloner.*`): the only code
  that creates or deletes tenants. Request threads never clone.
- The pool keeps `app.demo.pool.warm-size` (3) WARM clones of the seed: job `platform.sandbox-pool` every
  `app.demo.pool.interval` (15 s) when the job runner is on, else on the pool's own `sandbox-pool` thread. A pass holds
  a JVM lock and the Postgres advisory lock `hashtextextended('platform.sandbox-pool', 0)` on a cloner connection
  (SPEC 2.10), deletes RETIRED sandboxes, clones up to the warm size (`platform_pool_add_sandbox`: clone and WARM in
  one statement) and enforces the cap. The first pass after the seed is ready retires every WARM sandbox (clones of an
  older seed or a previous instance).
- `POST /api/auth/demo-login` claims a WARM sandbox with `platform_claim_sandbox` (FOR UPDATE SKIP LOCKED; it becomes
  CLAIMED) and asks for a refill; with none it waits up to `app.demo.pool.claim-timeout` (5 s), then 503
  `demo_warming_up` with `Retry-After: 5`. Nothing is claimed while the seed is building. New sandboxes count against
  the per-client limit (10 per hour, 429 `rate_limited`); a 503 gives the unit back. `POST /api/demo/reset`
  (`demo:reset`) claims a fresh sandbox for the same persona, then retires the old one (its sessions end at once; the
  pool worker deletes it on its next pass, never on the request: decision 27). One client holds at most 4 live
  sandboxes (`max-live-per-client`; decision 30).
- `SeedTemplateBuilder` (named interface `platform-demo`, implemented by the seed builder): `isReady()`. Until every
  such bean is ready the pool clones nothing and readiness (`/actuator/health/readiness`, indicator `demoPool`) is
  DOWN; after that it is UP while the pool holds a WARM sandbox (or the pool or job runner is off).
- `SandboxReaper` (every 10 min, `app.demo.purge.*`): deletes CLAIMED/RETIRED sandboxes idle longer than
  `app.demo.sandbox.idle-ttl` (24 h), then beyond `app.demo.sandbox.max-count` (20, WARM ones count but are never
  deleted) the RETIRED and least recently active ones, sparing claimed sandboxes active within
  `cap-spares-active-for` (15 min, decision 30); then orphan blobs (section 12).

## 17. Users and role grants (PRODUCT 8.1, SPEC 3.4)

- `GET /api/users` (`admin:users` or `grants:approve`): the tenant's users with their ACTIVE and PENDING grants.
- `POST /api/role-grants {userId, role, entityIds?, validFrom?, validTo?, amountCapMinor?}` (`admin:users`): a role
  holding an approval or money permission (`Permission.isApproval()` / `isMoney()`) is granted PENDING with a
  `ROLE_GRANT` approval (never auto-approved; the owner decides; `grant.requested`), other roles are ACTIVE at once
  (`grant.created`). Approval activates it (`grant.activated`), rejection ends it (`grant.rejected`).
- `POST /api/role-grants/{id}/revoke {reason}` (`admin:users`): ACTIVE or PENDING (its approval is cancelled), else
  409 `grant_not_active`; `grant.revoked`.
- Segregation of duties (409, type `segregation_of_duties`): `no_self_grant`, `no_self_revoke`, and the grantee
  never decides their own grant. Errors: 400 `unknown_role` (`knownRoles`), 400 `unknown_entity`, 400
  `invalid_validity`, 404 unknown user, 409 `user_cannot_hold_roles` (system and portal users).
- Activation and revocation bump the grantee's `session_version`: their open sessions get 401 at once.
- `UserGrants.validGrants(userId, asOf)` / `ValidGrant.covers(permission, entityId, amountMinor)`: the grant check
  modules use for their own maker-checker decisions.

## 18. Entity settings and parties (PRODUCT 8.3, 8.4)

- `GET /api/entities/current` (`X-Mizan-Entity` or the default entity, section 3): the entity (ETag = version), the
  business date, its calendar (weekend days, holidays, `verifyNote`) and the approval matrix in force (each subject
  type's policy and rules).
- `PUT /api/entities/{id}/settings {holidays, display}` (`admin:settings`, `If-Match`): holidays on or before the
  business date are immutable (422 `holiday_in_past` with `businessDate`); the list replaces the future holidays
  (400 `duplicate_holiday`); `display` (an object, else 400 `invalid_display_settings`) is stored under
  `settings.display`. Audited `entity.settings_updated`; the calendar cache is evicted
  (`BusinessCalendar.evictCache`).
- `GET /api/parties?kind=` (signed in): the tenant's parties.

## 19. Architecture and contract tests

- `ModularityTest` (replaces Sanf's `ModularityTests`): no cycles, and other modules use the platform only through its
  named interfaces (`platform-demo` is `SeedTemplateBuilder`).
- `SqlContractTest` (SPEC 1.2, on the sources: migrations and SQL-looking Java string literals): SQL of one owner
  reaches another owner's schema only through `<schema>.v_*` views and `<schema>.fn_*` functions, never a base table;
  business-schema SQL (every owner but the platform) never reads the database clock (`now()`, `current_date`,
  `current_timestamp`, `localtimestamp`; DDL `default now()` is allowed). Owners: migrations by version range
  (`lanes.md` section 3), Java by top-level package; `ledger`, `posting` and `tax` are one owner.
- `RowLevelSecurityIT` (section 2), `NonSuperuserMigrationIT` (migration as an ordinary `mizan_owner`, both roles
  NOSUPERUSER/NOBYPASSRLS, the app role cannot delete tenants, the cloner can and sees no business rows).
- `OpenApiContractIT`: GET `/api/openapi`, keys sorted, 2-space indent, LF, trailing newline (deterministic);
  writes `target/openapi.json` and `../web/src/api/openapi.json` when `web/src/api` exists (override:
  `-Dmizan.openapi.output=...`). Test endpoints (`/api/test/**`) and mocks (`/mock/**`) never appear.

## 20. Configuration and environment

| Variable | Used by | Default (DEV-ONLY) |
|---|---|---|
| `MIZAN_CLONER_DB_PASSWORD` | migration (placeholder `cloner_db_password`) and API (`app.demo.cloner.password`): must be equal | `mizan_cloner_dev` |
| `MIZAN_CLONER_DB_URL`, `MIZAN_CLONER_DB_USER` | the pool worker's DataSource | the API's URL, `mizan_cloner` |
| `MIZAN_DATA_KEY`, `MIZAN_DATA_KEY_ID` | connector secrets (base64 of 32 random bytes; new id when rotating) | a readable dev-only key, `dev-1` |
| `MIZAN_DEMO_POOL_ENABLED` | the warm pool's background refill | `true` |
| `SPRING_PROFILES_ACTIVE=mocks` | `/mock/**` provider mocks | off (compose: `mocks`) |
| `APP_AUTH_MODE` | `app.auth.mode` (ADR-015) | `demo` |
| `APP_AI_MODE` | `app.ai.mode` (ADR-014); anything but `off` fails the startup in R1/R2 | `off` |
| `MIZAN_WEBHOOK_PAYLOAD_RETENTION` | `app.webhooks.payload-retention` | `30d` |

Test contexts: `@PlatformWebTest`, `@PlatformDataTest` (plain context), `@PlatformServicesTest` (plus
`PlatformTestBeans` and profile `mocks`). Helpers: `TestSandbox` (a fresh sandbox; `as(user, perms)` builds a session
JWT for a seed user's copy), `TestJobRunners.runDue(context, handler)`, `TestcontainersConfiguration.clonerJdbc()`,
`DemoBrowser.send(request)`.

## 21. R1 build additions (portfolio review: SPEC 2.3, 2.6, 2.6a, 5.1, 8.1; ADR-013/014/015)

- **Auth mode** (`app.auth.mode=demo|prod`, enum `security.AuthMode`, `${APP_AUTH_MODE:demo}`; `AuthProperties`
  `app.auth.mode` / `app.auth.personas-enabled`). `@ConditionalOnDemoMode` registers the demo machinery only in demo:
  `DemoSessions`, `Sandboxes`, `SandboxPool`, `SandboxPoolJob`, `SandboxPoolScheduler`, `SandboxReaper`, the rate
  limiter and cloner, `DemoResetController`, `ClockController`, `ClockAdvanceService`, `DemoFilesController`.
  `@ConditionalOnPersonaLogin` (demo and personas not switched off) registers `PersonaLoginController`
  (`GET /api/auth/personas`, `POST /api/auth/demo-login`); `AuthController` (`/me`, `/logout`, backed by
  `UserSessions`) exists in every mode. Beans that sign in without a password implement the marker `PersonaLogin`;
  `AuthModeGuard` (a BeanFactoryPostProcessor) fails the startup in prod when such a bean is defined, and binding
  `AuthProperties` fails when `personas-enabled=true` with prod, both before any bean (or DB pool) is created.
  `@EnableScheduling` moved to `jobs.SchedulingConfiguration` (every mode). `GET /api/meta/auth` (public) ->
  `{"mode":"demo"}` / `{"mode":"prod"}`. In prod, `/api/demo/**` answers 401 without a session and 404 with one
  (the routes do not exist; the security chain still asks for a session first); the persona paths answer 404.
- **AI switch** (package `platform.ai`, named interface `platform-ai`): `AiMode` (`auto|live|mock|off`,
  `${APP_AI_MODE:off}`), `AiProperties` (`app.ai.mode`, `app.ai.model`), SPI `AiStatusProvider`, record
  `AiStatus(mode, model, effortDefaults, fixtureSetVersion)` (nulls omitted, so off is exactly `{"mode":"off"}`),
  `AiStatusService`, and `AiModeGuard` (startup fails for any mode but off without a provider bean).
  `GET /api/meta/ai` (public). `tenant.ai_enabled` (V1, default false) shows read-only as `aiEnabled` in
  `GET /api/entities/current`.
- `GET /api/entities/current` adds the top-level members `id, code, nameEn, nameAr, functionalCurrency, timeZone,
  mode, aiEnabled` (the nested `entity` etc. stay).
- `GET /api/audit-events` returns `AuditEventPage {items, page, size, total, nextCursor}`: keyset paging by `cursor`
  (opaque, `(at, id)` descending; 400 `invalid_cursor`), offset `page` when no cursor. `/api/audit` stays as the
  deprecated offset alias (`PageResponse`).
- Webhook payload retention: `app.webhooks.payload-retention` (`MIZAN_WEBHOOK_PAYLOAD_RETENTION`, default `30d`,
  at least `1d`); `WebhookRetentionScheduler` enqueues the system job `platform.redact-webhook-payloads` daily
  (dedupe `daily`), which calls `platform_redact_webhook_payloads` (SECURITY DEFINER, cross-tenant, final statuses
  only). `InboxEntry` gains `payloadRedactedAt`; replaying a redacted delivery is 409 `webhook_payload_redacted`.
- Already done by the contracts integrator and verified: the SPEC 2.5 SQLSTATE and constraint mappings, multipart
  limits 25 MB / 26 MB, a missing multipart part -> 400 `validation_failed` with `field` = the part name.
- Tests: `PrincipalIsolationIT`, `RowLevelSecurityIT` (every readable relation, `target/artifacts/rls-coverage.json`),
  `AuthModeIT` (a prod context), `MetaAiIT`, `WebhookRedactionIT`, cursor paging in `AuditLogIT`, the missing part in
  `IdempotencyIT`, the top-level members in `SettingsIT`.
- `EntityIsolationIT.theScopeFailsClosedForAnUnknownPrincipalOrAMalformedList` still overrides the settings with a raw
  `set_config` inside a helper-bound transaction: on purpose, it feeds values the helpers can never produce.

## 21a. Not in R1

- Commerce's `WebhookProcessor` beans for `SHOPIFY_MOCK` / `COURIER_FEED_MOCK` (lane B) and the seed builder's
  `SeedTemplateBuilder` bean (generator lane).

## 22. Decisions

1. Entity scope is fail closed in SQL (`platform_entity_scope()` returns `{}` for an unknown principal kind or a
   malformed list) and enforced on writes (WITH CHECK).
2. `EntityContext` falls back to the first entity of the scope when the primary entity is out of scope.
3. `setGoLiveState` checks the scope itself (403) instead of failing later on the audit insert.
4. The audit DTO and Java API keep Sanf's `entityType`/`entityId` names for the subject; the columns are renamed.
5. `enqueueOnce` keys are per tenant (prefix) and RUNNING jobs also suppress duplicates.
6. `ClockView` is `{asOfDate, entityTimeZone, nextBusinessDay}`; a tenant without an entity falls back to
   `asOfDate + 1` and the default zone.
7. `templates:activate` is not an approval permission (no `*` in SPEC 3.4).
8. `Money` hides its boolean helpers from JSON (`@JsonIgnore`), so it serializes as its two components.
9. Placeholder beans (501) for P2's services, so the shared application context starts for every module.
10. `approval_decision` carries `entity_id` (its request's, checked by the guard trigger, P0002 otherwise), so the
    entity policy covers decisions too; the guard also raises MZ004 (`rule` `maker_cannot_decide`) when the maker
    decides.
11. The entity policy evaluates the scope once per statement: `entity_id = any ((select platform_entity_scope())::uuid[])`
    (the cast keeps Postgres from reading `any ((select ...))` as a row-wise subquery).
12. Approval permissions are checked against role grants in the database (`UserGrants`: ACTIVE, valid on the business
    date, entity and amount cap), not against the session's `perms`, so a revoked or expired grant decides nothing.
13. A role grant is PENDING (owner approval, `ROLE_GRANT`) when the role holds an approval or a money permission
    (`moneyaccounts:manage`); every other role is ACTIVE at once. Self grant, self revoke and deciding one's own grant
    are segregation-of-duties violations; activation and revocation end the grantee's sessions (session version).
14. Webhook MAC input is `<timestamp>\n<eventId>\n<topic>\n` + body, so a captured delivery cannot be replayed with a
    new timestamp or a new event id (which would also bypass deduplication). Bad signatures store nothing; duplicates
    are stored as DUPLICATE rows for the replay view and answered 200; the timestamp tolerance is 5 minutes of real
    time (not the business date).
15. "Apply in source order" is arrival order per connector (`received_at`, id), enforced by a transaction-scoped
    advisory lock per connector; a failed delivery is retried by its own job and does not block later deliveries.
16. Seeded connectors carry no secret: one is generated (and audited) on first use, so migrations hold no secrets.
17. Idempotency keys are per tenant, user and scope; 5xx responses and exceptions are not stored; replays are the
    stored bytes (bodies are kept as text, never as `jsonb`, which reorders keys).
18. Request threads never clone: refills run in the job `platform.sandbox-pool` or on the pool's own thread, as
    `mizan_cloner`. Passes are serialized by a JVM lock plus a Postgres advisory lock (lock timeout 60 s). The first
    pass after the seed is ready retires every WARM sandbox (retire and claim skip each other's rows: SKIP LOCKED), so a
    restart with a new seed never hands out stale clones. No claims while the seed is building; a 503 refunds the
    rate-limit unit.
19. The sandbox cap counts WARM sandboxes but never deletes them; RETIRED ones go first, then the least recently active.
20. Blobs are deleted only after a grace period (default 1 h, minimum 10 min) and storing existing content refreshes
    the blob, so an upload never references a blob the purge is removing.
21. Entity settings: holidays on or before the business date are immutable; the submitted list replaces the future
    ones; display settings live under `settings.display`.
22. `GET /api/users` needs `admin:users` or `grants:approve` (the owner decides grants and must see who they are for);
    `GET /api/outbox`, `/api/parties`, `/api/entities/current` and the sample files need only a session.
23. The OpenAPI contract is written deterministically (sorted keys) and only when `web/src/api` exists, so lane copies
    without the web folder do not create it.
24. `@PlatformServicesTest` runs with profile `mocks` (like the compose demo), so the provider mocks are tested without
    another application context.
25. **Per-entity permissions** (fixer finding SEC-1). The session token carries `eperms` (per entity of the scope, the
    permissions of the grants covering it; a grant without an entity list covers all) and `dent` (the default entity:
    the primary one when in scope, else the first). A request's permissions, both the Spring authorities and
    `SessionUser.permissions()`, are those of its `X-Mizan-Entity` entity, else of `dent`; a header naming no entity of
    the map (or not an id) gives none. Tokens without `eperms` (issued before, tests' hand-made tokens) keep `perms`.
    `amount_cap_minor` is still not enforced per entity (unchanged).
26. **Webhook abuse limits** (SEC-2, SEC-3). A connector's rate limit is spent only after the signature and timestamp
    verified (`WebhookIntakeService.deliver(..., authenticated)`), so unsigned floods cannot use it up; every rejected
    delivery (404, 409 inactive, 400 headers, 401, 413) spends the client address's own allowance
    (`app.webhooks.client-failure-limit`, 60 per minute), and an address that used it up gets 429 before any lookup.
    `WebhookBodyLimitFilter` refuses a body over `app.webhooks.max-body-size` (413 `payload_too_large`) from the
    declared length, or after reading at most the limit plus one byte, before anything buffers it; nginx has a
    `location /api/webhooks/` with `client_max_body_size 1m`.
27. **Demo reset does not delete on the request** (SEC-4): the old sandbox is retired (its sessions end at once) and the
    pool worker deletes RETIRED sandboxes on its next pass, so a request still running in another tab never races a
    whole-tenant delete.
28. **Moving the demo clock revokes changed sessions** (SEC-5): a grant that starts or ends between the old and the new
    business date revokes its user's sessions (`SessionVersions.revoke`), because a session carries the grants valid
    when it was issued. The seed's grants do not change in the tour's range, so the tour keeps its sessions.
29. **The webhook inbox masks personal data** (SEC-7): `GET /api/webhook-inbox` and the replay answer show payloads
    through `WebhookPayloadMasking` (customer and address objects masked except ids, places and timestamps; contact and
    name fields masked anywhere; the order `name`, ids, amounts and line items kept). The stored payload is unchanged
    (processing and replays need it) and still redacted after the retention period.
30. **Sandbox fairness** (SEC-8): one client address holds at most `app.demo.sandbox.max-live-per-client` (4) live
    sandboxes, claiming one more retires its oldest; the cap (`max-count`) never deletes a claimed sandbox active
    within `cap-spares-active-for` (15 min), so one visitor's new sandboxes cannot evict visitors who are using theirs
    (the cap may be exceeded until they go idle). The per-client list is in memory per instance, like the rate limit.
31. **A cut-over starts a month** (fixer finding M6): `legal_entity_cut_over_month_start_check` (V160) requires
    `cut_over_date` to be the 1st and `opening_period_end` the day before. A mid-month cut-over made the OPENING period
    and the first REGULAR month overlap, so the period router booked pre-cut-over documents as current. Nothing in R1
    sets these dates through the API.
