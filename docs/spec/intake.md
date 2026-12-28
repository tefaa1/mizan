# Statement intake (module `intake`, schema `intake`): internal design

Lane B, R1. The contracts phase delivered the schema (V40), the SQL contract views, the public Java API, the REST
surface (bodies answer 501), the template DSL with its validator, the seed template manifests, the baseline lexicon
and this design. The build phase implements it as written here. When this file and `docs/SPEC.md` disagree, SPEC
wins: report the conflict, do not code around it silently.

Sources:
- `docs/SPEC.md`: 4.1 (module rules), 4.2 (jobs), 4.4 (views), 5.4 (intake), 6.3 (tour files), 8 (tests), 10 (tour).
- `docs/PRODUCT.md`: module 4 (statement intake), 4.1 (revisions), 4.5 (go-live), 5.1 (template equivalence), 8.6
  (Arabic canonicalization).
- `docs/spec/generator.md`: 2 (file table), 3 (layouts 3.1-3.8), 6-7 (world facts, planted cases).
- `docs/spec/platform.md`: tenancy, clone steps, jobs, audit, approvals, documents, events.
- Consumers: `settlement.md` 6.1-6.2 and 12, `banking.md` 6.1, 6.4 and 20, `disputes.md` 9.6, `ledger.md` 11.1.

## 1. Summary

Intake turns an uploaded provider, bank or go-live file into one verified statement with canonical lines, and hands it
to the module that consumes its kind. The pipeline is SPEC 5.4's: upload, SHA-256 dedupe, scan, layout fingerprint,
template (stored, baseline, or the manual mapper), parse, oracle, publish. A re-issued statement with the same
business key `(counterparty, statement_ref, period)` becomes revision n+1 with a line diff.

R1 supports five kinds (`StatementKind.supportedInR1()`):

| Kind | Line types | Consumer job (`StatementKind.publishJobType()`) | Tour |
|---|---|---|---|
| REMITTANCE | PARCEL, ADJUSTMENT | `settlement.process-statement` | 5, 6, 7 |
| BANK | CREDIT, DEBIT | `banking.process-statement` | 8 |
| COURIER_RESPONSE | RESPONSE | `disputes.process-response` | 11 |
| OPENING_TB | TB | `ledger.golive-file-published` | 2 |
| OPENING_ITEMS | PENDING_COD, REMITTANCE_IN_TRANSIT, PROVIDER_PAYABLE, BANK_BALANCE | `ledger.golive-file-published` | 2 |

The other ten kinds of PRODUCT module 4 exist in the enum and the check constraints. Their files are refused
(`kind_not_supported`) until a later release adds their line records and consumers.

Intake owns the statement state. Consumers move a published statement only through the job
`intake.transition-statement` (section 8.11). The canonical line shapes are the ones the consumers asked for
(section 9.4).

## 2. Files (lane-owned paths)

| Path | Content |
|---|---|
| `backend/src/main/java/app/mizan/intake/` | Public API: `StatementKind`, `LineType`, `ImportFileState`, `StatementState`, `OracleMethod`, `FeeType`, `RemittanceStatus`, `ReturnReason`, `AdjustmentKind`, `ResponseDecision`, `OpenItemType`, `CanonicalLine` (+ `RemittanceLine`, `BankLine`, `CourierResponseLine`, `OpeningTbLine`, `OpeningItemLine`), `StatementPublished`, `TransitionStatement`, `ProcessFile`, `IntakeJobs`, `IntakeApi` |
| `.../intake/internal/` | `RejectReason`, `UnimplementedIntakeApi` (contract-phase stub, delete when implementing) |
| `.../intake/internal/template/` | Template DSL records (`TemplateDsl`, `ValueSource`, `RowFilter`, `CanonicalField`, `StatementField`, `DeclaredTotal`, ...), `TemplateDslCodec`, `TemplateDslRules`, `TemplateManifest`, `TemplateState`, `TemplateSource` |
| `.../intake/web/` | Controllers (`ImportFileController`, `TemplateController`, `StatementController`), DTOs, `IntakePermissions`, `IngestionProgress`, `IntakeWebConfiguration` (SSE topic) |
| `backend/src/main/resources/db/migration/V40__intake.sql` | Schema, views, clone steps. V41-V49 are reserved for intake. |
| `backend/src/main/resources/intake/templates/*.json` | 11 template manifests (section 6.10) |
| `backend/src/main/resources/intake/baseline/lexicon.json` | Baseline lexicon (section 7) |
| `backend/src/test/java/app/mizan/intake/**` | Contract tests (section 13) |
| `web/src/features/intake/` | Import center and mapper screens (build phase) |
| `docs/spec/intake.md` | This file |

## 3. Tables

The rules for all four tables:
- Every table has `tenant_id -> tenant on delete cascade` and forced RLS with the tenant policy (`platform_enable_rls`).
- `import_template` is tenant-wide, because a layout belongs to a counterparty and parties are tenant-wide.
- `import_file`, `statement` and `statement_line` carry amounts and are entity-owned. They also have
  `entity_id -> legal_entity` and the restrictive entity policy (`platform_enable_entity_rls`).
- Times come from `AppClock.instant()` and business dates from `AppClock.today()`. SQL never calls `now()` or
  `current_date`.
- Amounts are `bigint` minor units next to an ISO 4217 `currency`.
- Ids are UUIDv7 (`Ids.newId()`).

### 3.1 `intake.import_file` (entity-owned)

One row per upload.

| Column | Type | Rule |
|---|---|---|
| `id, tenant_id, entity_id` | uuid | entity = the request's entity (`X-Mizan-Entity` or primary) |
| `file_name` | text | 1-255 characters, as uploaded (no path) |
| `content_type` | text | as sent. The scan decides the format from the bytes, never from this value. |
| `size_bytes` | bigint | 1 .. 26,214,400 (25 MB) |
| `sha256` | bytea(32) | of the bytes. The view shows it as hex. |
| `document_id` | uuid -> document | the stored bytes (`Documents.store`, kind UPLOAD, subject `intake.import_file`/id) |
| `format` | text null | CSV, XLSX or MT940, set by the scan |
| `kind` | text null | the upload hint, else the template's kind |
| `counterparty_party_id` | uuid null -> party | the upload hint, else the template's counterparty |
| `fingerprint` | text null | hex SHA-256 layout fingerprint (6.9), set by the scan |
| `state` | text | `ImportFileState` (4.1) |
| `template_id, template_version` | uuid, int | both set or both null. Required from TEMPLATE_FOUND on (except REJECTED). |
| `oracle_method` | text null | `OracleMethod`. Required in VERIFIED, UNVERIFIED and PUBLISHED. |
| `oracle_report` | jsonb object null | `OracleReportView` (section 5) |
| `row_count` | int null | data rows parsed into lines |
| `error_count`, `errors` | int, jsonb array | all row errors counted. `errors` keeps the first 200 as `[{row, column, field, code, message}]`. |
| `reject_reason` | text null | `RejectReason` (closed list), set exactly when `state = REJECTED` |
| `oracle_bank_line_id` | uuid null | tier 2: the bank `statement_line` whose credit verified the file. There is no FK because of the clone order. |
| `spot_check_request_id` | uuid null | the open or last SPOT_CHECK approval request |
| `uploaded_by, uploaded_at` | uuid, timestamptz | the uploader (the maker of STATEMENT_REVISION approvals) |
| `state_changed_at` | timestamptz | real time of the last transition |
| `version` | int | optimistic lock (no endpoint takes If-Match on files, see D7) |

Checks:
- `import_file_template_pair_check`
- `import_file_template_state_check`: no template only in UPLOADED, SCANNED, NEEDS_MAPPING or REJECTED
- `import_file_oracle_state_check`
- `import_file_rejected_check`

Indexes:
- dedupe `unique (tenant_id, entity_id, sha256) where state <> 'REJECTED'`
- list `(tenant_id, entity_id, uploaded_at desc, id desc)`
- `(tenant_id, fingerprint) where state = 'NEEDS_MAPPING'`, used to resume files on activation
- `template_id`
- `document_id`

`RejectReason` values:

| Reason | Set by | Meaning |
|---|---|---|
| UNSUPPORTED_FORMAT | scan | not CSV, XLSX or MT940 (legacy XLS, PDF, encrypted OOXML, binary) |
| UNSAFE_CONTENT | scan | zip-bomb limits, DOCTYPE/XXE, macros, size caps (8.3) |
| KIND_NOT_SUPPORTED | lookup | hint or template kind not supported in R1 (Java upload path; HTTP refuses earlier) |
| HINT_MISMATCH | lookup, statement | the template found, or the counterparty the file names, disagrees with a hint |
| PARSE_ERRORS | parse | at least one row error, or a required statement value missing |
| NO_LINES | parse | no data row survived the row filters |
| ORACLE_FAILED | oracle | no tier passed (section 5) |
| COUNTERPARTY_UNKNOWN | statement | the kind needs a counterparty and none resolves |
| REVISION_PENDING | statement | another revision of the business key is PENDING |
| SAME_CONTENT | statement | same `lines_hash` as the latest revision (different bytes, same statement) |
| SPOT_CHECK_REJECTED | approval | the SPOT_CHECK approval was rejected |
| REVISION_REJECTED | approval | the STATEMENT_REVISION approval was rejected |

### 3.2 `intake.statement` (entity-owned)

One row per revision. A statement exists once its file passed the oracle. It is PENDING until it is published (a spot
check or a revision approval is outstanding), and REJECTED if that never happens.

| Column | Rule |
|---|---|
| `import_file_id` | unique: one statement per file |
| `kind, counterparty_party_id` | counterparty required unless the kind is OPENING_TB, OPENING_ITEMS, CASH_COUNT, PAYROLL or STOCK_SNAPSHOT (`statement_counterparty_check`) |
| `statement_ref` | 1-200 characters, the counterparty's number (e.g. `SWF-2026-10`), or derived (6.6) |
| `statement_key` | display key `{partyCode}:{statementRef}` (`SWIFT:SWF-2026-10`), or `{KIND}:{statementRef}` without a counterparty. Ledger keys use it as `REMIT:{statementKey}`. |
| `period_start <= period_end, statement_date` | business dates |
| `account_ref` | BANK: account number or IBAN as printed (MT940 `:25:`). Banking routes on it. |
| `revision, supersedes_statement_id` | `(revision = 1) = (supersedes is null)` (`statement_supersedes_check`); not self |
| `state` | `StatementState` (4.2); `published_at` is null exactly in PENDING and REJECTED |
| `oracle_method` | the tier that verified the lines |
| `currency` | ISO 4217 code of every line |
| `opening_balance_minor, closing_balance_minor` | BANK, when the file states them |
| `declared_net_minor` | REMITTANCE `NET_TOTAL`; BANK closing minus opening; COURIER_RESPONSE `ACCEPTED_TOTAL`; OPENING_TB `DEBIT_TOTAL - CREDIT_TOTAL`; null when the file declares none |
| `computed_net_minor, line_count` | Σ `amount_minor` and count of the lines |
| `declared_totals, computed_totals` | `{DeclaredTotal: long}` (section 5) |
| `lines_hash` | 8.6 |
| `revision_request_id` | the STATEMENT_REVISION approval, if any |
| `state_changed_at, created_at, version` | |

Business key: `unique (tenant_id, entity_id, kind, counterparty_party_id, statement_ref, period_start, period_end,
revision) nulls not distinct where state <> 'REJECTED'`. One successor per statement:
`unique (supersedes_statement_id) where ... and state <> 'REJECTED'`. Other indexes:
- list `(tenant_id, entity_id, statement_date desc, id desc)`
- `(tenant_id, statement_key)`
- `(tenant_id, counterparty_party_id, period_end)`

### 3.3 `intake.import_template` (tenant-wide)

There is one row per template version. Versions of one template share `family_id`, which is the id of version 1.

| Column | Rule |
|---|---|
| `family_id, template_version` | unique per tenant |
| `name` | 1-120 characters |
| `kind, counterparty_party_id` | the statements it produces; counterparty null only for layouts that name it per file (go-live) |
| `format` | the DSL's |
| `fingerprint` | the layout fingerprint of the sample or preview file (6.9) |
| `dsl` | the `TemplateDsl` JSON (section 6) |
| `state` | `TemplateState` (4.3) |
| `source` | SEED, MAPPER, BASELINE, AI_DRAFT (R3) |
| `author_id` | creator, or the last editor of a DRAFT (8.9). The maker of its SPOT_CHECK approvals, so the author can never decide them (8.12). |
| `activated_by/at, suspended_at/reason/by_file_id, retired_at` | lifecycle stamps (checks: ACTIVE needs `activated_at`, SUSPENDED `suspended_at`, RETIRED `retired_at`) |
| `preview_import_file_id, preview_outcome, preview_oracle_method, previewed_at, preview_report` | the last preview. All set or all null (`import_template_preview_check`). `preview_report` = `TemplatePreviewView` without ids (no ids inside jsonb, see D5). |
| `spot_check_request_id, spot_check_passed_at` | spot check of an UNVERIFIED preview (8.12) |
| `version` | If-Match of activation |

Uniqueness: one ACTIVE version per family `(tenant_id, family_id) where state = 'ACTIVE'`, and one ACTIVE template
per layout `(tenant_id, fingerprint) where state = 'ACTIVE'`. A lookup by fingerprint is therefore exact.

### 3.4 `intake.statement_line` (entity-owned, append-only)

| Column | Rule |
|---|---|
| `statement_id, line_no` | unique, 1.. in file order |
| `line_type` | `LineType` (closed list) |
| `line_key` | identity within the business key, unique per statement (8.6); revisions are diffed on it |
| `line_hash` | hex SHA-256 of the canonical line without `lineNo` (8.6) |
| `source_row` | CSV record, sheet row, or MT940 `:61:` ordinal |
| `txn_date, value_date` | `CanonicalLine.txnDate()`, `valueDate()` (BANK) |
| `reference, reference_normalized` | `CanonicalLine.reference()` and its normalized form, both null together |
| `awb, awb_normalized` | both null together |
| `carrier_code` | aggregator lines |
| `amount_minor, currency` | `CanonicalLine.amountMinor()`, signed |
| `description, description_normalized` | both null together |
| `payload` | the whole canonical line as JSON: `{"kind": ...}` plus the record components and nothing derived (`CanonicalLineJsonTest`). Read it back with `jsonMapper.treeToValue(payload, CanonicalLine.class)`. |
| `created_at` | real time |

Normalization:
- `awb_normalized` and `reference_normalized` use the AWB rule of `commerce.fn_normalize_awb`: NFKC, Arabic-Indic
  digits to ASCII, keep `[0-9A-Za-z]`, upper case.
- When that rule yields nothing, both columns are stored null. The printed text stays in `payload`.
- `description_normalized` = `ArabicText.normalizeForMatch(description)`.

Indexes:
- `(tenant_id, awb_normalized)`
- `(tenant_id, reference_normalized)`
- bank credits `(tenant_id, entity_id, currency, amount_minor) where line_type = 'CREDIT'`, used by tier 2

### 3.5 Grants and RLS
- `mizan_app` has select, insert and update on `import_template`, `import_file` and `statement`.
- On `statement_line` it has select and insert only, with update, delete and truncate revoked.
- No table grants delete or truncate. Sandbox teardown runs through `platform_delete_tenant` (cascade).
- Default privileges: new relations in schema `intake` are readable by `mizan_app`. Writes are granted per table.
- RLS is enabled and forced on all four tables. The three entity-owned ones also carry the restrictive entity policy.
- `RowLevelSecurityIT` (platform) covers intake automatically.

### 3.6 SQL contract views (SPEC 4.4; all `security_invoker = true`, select-only)

Columns may be added but never renamed or dropped within a release.

| View | Columns |
|---|---|
| `intake.v_import_file` | `id, tenant_id, entity_id, file_name, sha256_hex, kind, counterparty_party_id, state, template_id, template_version, oracle_method, row_count, uploaded_by, uploaded_at, document_id` |
| `intake.v_statement` | SPEC's `id, tenant_id, entity_id, import_file_id, kind, counterparty_party_id, statement_ref, statement_key, period_start, period_end, statement_date, revision, supersedes_statement_id, state, oracle_method, currency, opening_balance_minor, closing_balance_minor, declared_net_minor, computed_net_minor, line_count` plus `account_ref, lines_hash, published_at`. PENDING and REJECTED rows are hidden. |
| `intake.v_statement_line` | SPEC's `id, statement_id, line_no, line_type, txn_date, value_date, reference, reference_normalized, awb, awb_normalized, carrier_code, amount_minor, currency, description, description_normalized, payload` plus `tenant_id, entity_id, line_key, line_hash, source_row`. Only lines of published statements are visible. |

Other modules read intake only through these views. Inside intake, Java reads the base tables.

### 3.7 Clone steps (V40)

`platform_clone_tenant` (SECURITY DEFINER) runs them for a SEED to SANDBOX clone, after the platform's steps
(document = 190).
They are plain functions in `public`, because `tenant_clone_step` requires that, with execute revoked from public.

| Ordinal | Function | Remapped |
|---|---|---|
| 4000 | `clone_intake_import_template` | `id, family_id, counterparty_party_id, author_id, activated_by, suspended_by_file_id, preview_import_file_id, spot_check_request_id` |
| 4010 | `clone_intake_import_file` | `id, entity_id, document_id, counterparty_party_id, template_id, oracle_bank_line_id, spot_check_request_id, uploaded_by` |
| 4020 | `clone_intake_statement` | `id, entity_id, import_file_id, counterparty_party_id, supersedes_statement_id, revision_request_id` |
| 4030 | `clone_intake_statement_line` | `id, entity_id, statement_id` |

`remap_id(seed_id, target)` is deterministic, so references across steps, including the unenforced ones, stay
consistent. jsonb columns never hold ids, so they are copied verbatim (D5). `IntakeContractIT` covers this: a SEED
tenant with a template, two files, a POSTED revision 1 and a PENDING revision 2 is cloned, and the views and the
remapped ids are compared.

## 4. State machines

Every transition writes one audit event (`AuditLog.record`, section 11) in the transaction that makes it. The enums
encode the tables (`next()`, `canMoveTo`), and `IntakeStateMachinesTest` pins them and replays the R1 tour.

### 4.1 Import file (`ImportFileState`)

| From | To | Trigger | Guard | Actor | Audit |
|---|---|---|---|---|---|
| (none) | UPLOADED | `POST /api/import-files`, `IntakeApi.upload` | size 1 B..25 MB; no non-REJECTED file with the same SHA-256 in the entity (else the existing file is answered) | HUMAN (uploader) / SYSTEM | `import_file.uploaded` |
| UPLOADED | SCANNED | process-file, scan step (8.3) | format sniffed; hardening passed | SYSTEM | `import_file.scanned` |
| UPLOADED | REJECTED | scan | UNSUPPORTED_FORMAT, UNSAFE_CONTENT | SYSTEM | `import_file.rejected` |
| SCANNED | TEMPLATE_FOUND | lookup (8.4) | ACTIVE template with the file's fingerprint; hints agree | SYSTEM | `import_file.template_found` |
| SCANNED | NEEDS_MAPPING | lookup | no ACTIVE template (the baseline may draft one, section 7) | SYSTEM | `import_file.needs_mapping` |
| SCANNED | REJECTED | lookup | HINT_MISMATCH, KIND_NOT_SUPPORTED | SYSTEM | `import_file.rejected` |
| NEEDS_MAPPING | TEMPLATE_FOUND | `intake.resume-waiting-files` after an activation (8.10) | the template is still ACTIVE and its fingerprint = the file's | SYSTEM (data names the activator) | `import_file.template_found` |
| TEMPLATE_FOUND | PARSED | parse (8.5) | the template read the file | SYSTEM | `import_file.parsed` |
| PARSED | VERIFIED | oracle (5) + statement (8.7) | tier SUMMARY_TOTALS, BANK_CREDIT_AND_COUNT or GOLIVE_TIE_OUT passed; statement created | SYSTEM | `import_file.verified` |
| PARSED | UNVERIFIED | oracle + statement | only ROW_IDENTITY passed; statement created PENDING | SYSTEM | `import_file.unverified` |
| PARSED | REJECTED | parse, oracle, statement | PARSE_ERRORS, NO_LINES, ORACLE_FAILED, HINT_MISMATCH (a COUNTERPARTY_CODE read from the file), COUNTERPARTY_UNKNOWN, REVISION_PENDING, SAME_CONTENT | SYSTEM | `import_file.rejected` |
| VERIFIED | PUBLISHED | publish (8.8) | statement PUBLISHED (no approval needed, or STATEMENT_REVISION approved) | SYSTEM / approver | `import_file.published` |
| VERIFIED | REJECTED | STATEMENT_REVISION rejected | REVISION_REJECTED | approver | `import_file.rejected` |
| UNVERIFIED | PUBLISHED | SPOT_CHECK approved (then STATEMENT_REVISION if needed) | 8.12 | approver | `import_file.published` |
| UNVERIFIED | REJECTED | SPOT_CHECK or STATEMENT_REVISION rejected | SPOT_CHECK_REJECTED, REVISION_REJECTED | approver | `import_file.rejected` |

REJECTED and PUBLISHED are final. A REJECTED file does not block the same bytes, so the user uploads it again after
fixing its template.

### 4.2 Statement (`StatementState`)

| From | To | Trigger | Guard | Actor | Audit |
|---|---|---|---|---|---|
| (none) | PUBLISHED | process-file (8.7-8.8) | file VERIFIED; no approval needed | SYSTEM | `statement.published` |
| (none) | PENDING | process-file | file UNVERIFIED (spot check), or the latest revision is BANKED or CLOSED (`revisionNeedsApproval()`) | SYSTEM | `statement.pending` |
| PENDING | PUBLISHED | approval handlers (8.12) | every needed approval granted | approver | `statement.published` |
| PENDING | REJECTED | approval handlers | an approval rejected | approver | `statement.rejected` |
| PUBLISHED | MATCHED, POSTED, DOES_NOT_FOOT, SUPERSEDED | `intake.transition-statement` | 8.11 | the requester's `actorKind` | `statement.state_changed` |
| MATCHED | POSTED, DOES_NOT_FOOT, CLOSED, SUPERSEDED | same | 8.11 | same | same |
| POSTED | BANKED, CLOSED, SUPERSEDED | same | 8.11 | same | same |
| BANKED | CLOSED, SUPERSEDED | same | 8.11 | same | same |
| DOES_NOT_FOOT | MATCHED, POSTED, SUPERSEDED | same | 8.11 | same | same |
| CLOSED | SUPERSEDED | same | 8.11 | same | same |
| any published | SUPERSEDED | publish of the next revision, for kinds other than REMITTANCE (8.8) | the successor is PUBLISHED | SYSTEM | `statement.state_changed` |

SUPERSEDED and REJECTED are final. No transition goes backwards: a bank reversal leaves BANKED in place (D12).

Who requests what in R1:

| Consumer | Requests |
|---|---|
| settlement | PUBLISHED -> MATCHED -> POSTED; PUBLISHED -> DOES_NOT_FOOT; DOES_NOT_FOOT -> MATCHED (ACCEPT_LINES); the predecessor {POSTED, BANKED, CLOSED, DOES_NOT_FOOT} -> SUPERSEDED once the revision is applied (settlement 12 b, d) |
| banking | BANK: PUBLISHED -> MATCHED -> POSTED; REMITTANCE: POSTED -> BANKED (banking 6.4) |
| disputes, ledger | nothing yet. They may request PUBLISHED -> POSTED once a response file or the opening journal is applied (section 15). |

CLOSED is allowed but no R1 consumer requests it. It is meant for R2, when every exception of a statement is
resolved.

### 4.3 Template (`TemplateState`)

| From | To | Trigger | Guard | Actor | Audit |
|---|---|---|---|---|---|
| (none) | ACTIVE | `IntakeApi.installActiveTemplate` (seed) | DSL valid for the kind; the sample parses and passes a VERIFIED tier; no ACTIVE template with that fingerprint (else that one is returned) | SYSTEM | `template.installed` |
| (none) | DRAFT | `POST /api/import-files/{id}/mapping`, baseline (7), AI draft (R3) | DSL valid (6.7) and binds the file (8.9) | HUMAN / SYSTEM | `template.drafted` |
| DRAFT | DRAFT | mapping with `draftTemplateId` | the draft is DRAFT; DSL valid | HUMAN | `template.updated` |
| DRAFT, SUSPENDED | ACTIVE | `POST /api/templates/{id}/activate` | 8.10 | HUMAN | `template.activated` |
| ACTIVE | SUSPENDED | process-file drift (5.5), SPOT_CHECK rejected (8.12) | | SYSTEM / approver | `template.suspended` |
| DRAFT, ACTIVE, SUSPENDED | RETIRED | activation of another version of the family | an older DRAFT, or the previous ACTIVE/SUSPENDED version | HUMAN | `template.retired` |

RETIRED is final. The tour's Nile mapping is a new version of the Nile family (`baseTemplateId` = Nile V1). When it
is activated, V1 is retired. A mapping without `baseTemplateId` starts a new family.

## 5. Oracle

The oracle decides whether the parsed lines are the statement. It tries the tiers in `OracleMethod` order, and the
first tier that applies and passes decides the outcome. The oracle compares totals exactly, in minor units: there is
no tolerance.

### 5.1 Totals
`DeclaredTotal` values are read by the template's `totals` value sources (amounts in the template's number format,
LINE_COUNT as an integer). Computed totals:
- LINE_COUNT: number of lines.
- REMITTANCE:
  - COD_TOTAL: Σ `codMinor`
  - FEES_TOTAL: Σ fees
  - `<TYPE>_FEE_TOTAL`: Σ fees of that type
  - VAT_TOTAL: Σ `vatMinor`
  - NET_TOTAL: Σ `netMinor`, including ADJUSTMENT lines
- BANK: DEBIT_TOTAL = Σ |debits|, CREDIT_TOTAL = Σ credits. When both balances are read, opening + Σ amounts must equal
  closing.
- COURIER_RESPONSE: CLAIMED_TOTAL and ACCEPTED_TOTAL.
- OPENING_TB: DEBIT_TOTAL and CREDIT_TOTAL.

`declared_totals` and `computed_totals` store both sides for every declared total.

### 5.2 Tiers

| Tier | Applies when | Passes when | File outcome |
|---|---|---|---|
| SUMMARY_TOTALS | the template declares at least one amount total or a balance pair (MT940 always has `:60F:`/`:62F:`) | every declared total equals its computed total; for BANK, balance continuity holds | VERIFIED |
| BANK_CREDIT_AND_COUNT | REMITTANCE; LINE_COUNT declared and equal to the line count | exactly one CREDIT line of a published, non-SUPERSEDED BANK statement of the entity exists with the statement's currency, `amount_minor` = computed net, `txn_date` in [statement_date, statement_date + 10 business days] (`BusinessCalendar.addBusinessDays`), and no other non-REJECTED file uses it as `oracle_bank_line_id`. Two or more candidates: the tier does not apply. | VERIFIED (`oracle_bank_line_id` set) |
| ROW_IDENTITY | REMITTANCE with COD_AMOUNT and NET_AMOUNT bound (PARCEL lines only); COURIER_RESPONSE; BANK with BALANCE_AFTER bound | the identity holds on at least 99.5% of the rows it applies to (`floor(0.005 n)` failures allowed). REMITTANCE: `netMinor = codMinor - Σ fees - vatMinor`. COURIER_RESPONSE: `identityHolds()`. BANK: running balance continuity. | UNVERIFIED: a statement PENDING with a 5-row spot check (8.12) |
| GOLIVE_TIE_OUT | OPENING_TB, OPENING_ITEMS (they skip the tiers above) | OPENING_TB: Σ debit = Σ credit; any declared totals match. OPENING_ITEMS: every line is valid. The amounts are tied out by the ledger's go-live, which blocks the opening journal. | VERIFIED |

None passes: REJECTED with ORACLE_FAILED.

### 5.3 Wrong template versus a statement that does not foot
PRODUCT keeps a wrong template apart from a statement that does not foot, because the second one is a claim:
- Tier 1 fails, but the rows read correctly (tier 2 or tier 3 passes). The file publishes, and its
  `declared_net_minor` differs from `computed_net_minor`. Settlement's footing check then moves the statement
  PUBLISHED -> DOES_NOT_FOOT and raises STATEMENT_DOES_NOT_FOOT. The lines are kept as printed.
- Tier 1 fails and tiers 2 and 3 fail too. The template misreads the file: REJECTED with ORACLE_FAILED, which is drift
  (5.5).

### 5.4 Report (`oracle_report`, `OracleReportView`)
- `outcome, method`
- `badge`: one line, e.g. "Verified: footer totals", "Verified: bank credit of 19 Nov and 173 rows", "Unverified: row
  identity on 172 of 172 rows, spot check required"
- `tiers[{method, applicable, passed, detail}]` in order
- `totals[{total, declared, computed, matches}]`
- `identityRowsChecked, identityRowsFailed, identityFailedRows` (the first 50)
- `bankStatementLineId`

The mapper and the file page render it as-is.

### 5.5 Drift
A file parsed with an ACTIVE template that it found by fingerprint can end REJECTED with PARSE_ERRORS or
ORACLE_FAILED. The headers are the same but the content no longer reads, which is drift. In the same transaction:
- the template goes ACTIVE -> SUSPENDED
- `suspended_reason` is set to the reject reason plus the first error
- `suspended_by_file_id` is set to the file
- the audit records `template.suspended`

A SUSPENDED template no longer matches, so the next file of the layout goes to NEEDS_MAPPING. There the mapper offers
the suspended version as the base. NO_LINES and the statement-level reasons are not drift.

## 6. Template DSL

A closed JSON language (SPEC 5.4) with no expressions or scripts. Its records are in
`app.mizan.intake.internal.template`.
`TemplateDslCodec` reads it strictly: unknown properties, nulls for primitives and trailing tokens are refused. A
structural error (Jackson, or a record constructor) gives 400 `malformed_request`. `TemplateDslRules.check(kind, dsl)`
lists the kind-rule problems, which give 422 `invalid_template` (6.7). Version 1 = `TemplateDsl.VERSION`. A null member
means the same as an absent one (except `dslVersion`), and so does an empty list or map. `TemplateDslCodec.write`
gives the stored form of `import_template.dsl`: defaults filled in, null and empty members omitted.

### 6.1 Document

| Member | Type | Default | Notes |
|---|---|---|---|
| `dslVersion` | 1 | required | |
| `format` | CSV, XLSX, MT940 | required | MT940 takes only `dslVersion`, `format`, `currency`: the built-in parser reads the tags |
| `csv` | `{encoding: AUTO\|UTF_8\|WINDOWS_1256, delimiter: COMMA\|SEMICOLON\|TAB\|PIPE}` | `{AUTO, COMMA}` | CSV only. AUTO = UTF-8 (BOM stripped), else Windows-1256 when the bytes are not valid UTF-8. |
| `sheet` | `{name}` or `{position}` (from 1) | the first sheet | XLSX only. A CSV template's value sources cannot name a sheet either. |
| `header` | `{firstRow >= 1, rowCount 1..2}` | required | two rows for parent/child headers (merged parents) |
| `data` | `{firstRow >= 2, end: LAST_ROW\|FIRST_BLANK_ROW}` | required (`end` LAST_ROW) | `firstRow` after the header rows |
| `columns` | `[{field, header: [1-2 texts] \| column: "A".."XFD", optional}]` | required, >= 1 | each field once; `optional` default false |
| `valueMaps` | `{CODE field: {printed text: code}}` | `{}` | code fields only, non-empty maps |
| `defaults` | `{field: value}` | `{}` | used when the column is missing (optional binding) or the cell is blank |
| `numbers` | `{digits: AUTO\|LATIN\|ARABIC_INDIC, decimalSeparator: DOT\|COMMA\|ARABIC, thousandsSeparator: NONE\|COMMA\|DOT\|SPACE\|ARABIC, sign: SIGNED\|PARENTHESES\|TRAILING_MINUS\|DEBIT_CREDIT}` | `{AUTO, DOT, COMMA, SIGNED}` | the separators must differ. An absent `thousandsSeparator` is COMMA after DOT, NONE after COMMA, ARABIC after ARABIC. |
| `dates` | YMD, DMY, MDY, EXCEL_SERIAL_1900, EXCEL_SERIAL_1904 | YMD | for text dates. XLSX date cells are read natively (1900 or 1904 per workbook). |
| `weightUnit` | KG, GRAMS | KG | |
| `currency` | ISO 4217 | null | null = the CURRENCY value, else the entity's functional currency |
| `rowFilters` | `[{filter: SKIP_BLANK} \| {filter: SKIP_LABEL, column, labels} \| {filter: STOP_AT_LABEL, column, labels}]` | `[]` | 6.5 |
| `statement` | `{StatementField: ValueSource}` | `{}` | 6.6 |
| `totals` | `{DeclaredTotal: ValueSource}` | `{}` | section 5 |

### 6.2 Rows and sheets
- Rows and columns count from 1 and from A, as Excel shows them. A CSV record is a row.
- Merged regions in the header rows: the parent's text applies to every column it spans. A two-row header path is
  `[parent, child]`.
- Merged regions in data rows: the value belongs to the top-left cell only.
- Hidden sheets are readable by name. Hidden rows and columns are read like visible ones.
- With FIRST_BLANK_ROW, the data region ends before the first all-blank row. With LAST_ROW, it ends at the sheet's last
  row. Row filters run inside the region.

### 6.3 Column bindings
- A binding by `header` matches the header path exactly after `ArabicText.normalizeForMatch` on both sides.
- A binding by `column` takes that column whatever its header says.
- A required binding whose header is missing in a file is a PARSE_ERRORS rejection (drift for an ACTIVE template). A
  missing `optional` binding uses the field's default, or null.
- Two columns with the same header path: the first one wins, and the preview warns.

### 6.4 Reading cells
Every text first goes through `ArabicText.canonicalize`: NFKC, bidi marks stripped, Arabic-Indic digits to ASCII.

| Value type | Rule | Row error codes |
|---|---|---|
| TEXT | canonical text; blank = null | |
| CODE | the field's value map, compared with `normalizeForMatch`, else the enum name itself; blank = default or null | `unmapped_value` |
| DATE | native date cells; text by `dates`; DATE_RANGE_CELL splits two dates | `unparseable_date` |
| AMOUNT | digits per `numbers.digits` (AUTO accepts Latin and Arabic-Indic), separators, sign per `numbers.sign`; to minor units with `Currencies.minorUnits` and `RoundingMode.UNNECESSARY`. A leading minus is accepted under every sign convention. | `unparseable_amount`, `too_many_decimals` |
| DECIMAL | as AMOUNT without the currency scale (WEIGHT: kilograms x 1000 to grams, HALF_UP) | `unparseable_amount` |
| INTEGER | LINE_COUNT | `unparseable_amount` |

Field rules:
- STATUS maps to `RemittanceStatus`, or to `RETURNED_REFUSED` / `RETURNED_UNREACHABLE`
  (`TemplateDslRules.RETURNED_WITH_REASON`). These two set status RETURNED and imply a `ReturnReason`. A non-blank
  RETURN_REASON cell wins over the implied reason. A reason with a status other than RETURNED is the row error
  `return_reason_without_return`.
- LINE_TYPE defaults to PARCEL in every R1 REMITTANCE manifest. An ADJUSTMENT row needs ADJUSTMENT_KIND (from a
  column or a default), else the row error `missing_value`.
- The fee fields map to `FeeType`:

  | Fee field | FeeType |
  |---|---|
  | DELIVERY_FEE | DELIVERY |
  | COD_FEE | COD_COLLECTION |
  | RETURN_FEE | RETURN |
  | REFUSAL_FEE | REFUSAL |
  | WEIGHT_SURCHARGE | WEIGHT_SURCHARGE |
  | OTHER_FEE | OTHER |

  Zero fees are dropped, so two layouts that differ only in an all-zero column give the same line (D9).
- NET_AMOUNT unbound: the net is `codMinor - fees - vat`. COD_AMOUNT unbound: the COD is 0.
- BANK with DEBIT_CREDIT: the amount is credit - debit. CREDIT when the amount is > 0, DEBIT when it is < 0, and the
  row error `zero_amount` when it is 0.
- Every line takes the statement currency. A different CURRENCY cell is the row error `currency_mismatch`.
- A canonical record constructor that throws gives the row error `line_invalid` with the message (for example a
  PARCEL without AWB and order number).

Other codes:
- `missing_value`: a required field is blank and has no default.
- `header_missing` (row = the last header row): a required binding's header is not in the file.
- `statement_value_missing` (row = the cell's row, or 0 when the value comes from the file name or the entity): a
  required statement value is blank or unreadable.
- `entity_opening_date_missing` (row 0): ENTITY_OPENING_DATE and the entity has no `opening_period_end`.

Any row error rejects the file with PARSE_ERRORS (D10). `errors` keeps the first 200 (`RowErrorView`).

### 6.5 Row filters
Labels compare with `normalizeForMatch`.
- SKIP_BLANK drops all-blank rows.
- SKIP_LABEL drops rows whose cell in `column` equals one of the labels (repeated sub-headers, the PCB opening-balance
  row).
- STOP_AT_LABEL ends the data region before the first row whose cell in `column` equals one of the labels (the
  `TOTAL` footers, the PCB totals and closing rows).

### 6.6 Statement values (`StatementField`, `ValueSource`)

`ValueSource` uses a `"source"` discriminator:

| Source | Members | Reads |
|---|---|---|
| CELL | `sheet?, cell` (A1) | one cell |
| LABELED_VALUE | `sheet?, labelColumn, label, valueColumn` | the first row (whole sheet, top-down) whose `labelColumn` cell equals `label` -> its `valueColumn` cell |
| DATA_COLUMN | exactly one of `field`, `header`, `column`; `pick: FIRST\|LAST\|MIN\|MAX` | over the data rows; MIN/MAX for dates and amounts |
| DATE_RANGE_CELL | `sheet?, cell, part: FIRST\|SECOND` | one of two dates in one cell (`من 01/11/2026 إلى 30/11/2026`) |
| FILE_NAME | `part: STEM\|MONTH_START\|MONTH_END\|DATE` | the upload's file name: stem, the first `yyyy-MM` token (first or last day), or the first `yyyy-MM-dd`. `-rev2` names still work. |
| CONSTANT | `value` | text |
| ENTITY_OPENING_DATE | | `legal_entity.opening_period_end` (`LegalEntities.find`); null is the error `entity_opening_date_missing` |

`sheet` defaults to the template's data sheet. Missing values are derived:
- STATEMENT_DATE = PERIOD_END.
- PERIOD_START and PERIOD_END = the earliest and latest line date.
- STATEMENT_REF = `{ACCOUNT_REF}:{PERIOD_START}..{PERIOD_END}` for BANK. Other kinds must read it.
- CURRENCY = the template's currency, else the entity's functional currency.
- COUNTERPARTY_CODE = the template's counterparty, else the upload hint (8.7).

ACCOUNT_REF, OPENING_BALANCE and CLOSING_BALANCE apply to BANK only.

### 6.7 Kind rules (`TemplateDslRules`)
`check(kind, dsl)` returns `Problem(path, message)` items. The mapper shows them next to the fields.
1. The kind must be supported in R1. MT940 is a BANK format.
2. Every bound field, default and value map belongs to the kind (`CanonicalField.kinds()`). Value maps exist only for
   CODE fields, and every code is in the field's vocabulary: `RemittanceStatus` (plus the two combined codes),
   `ReturnReason`, `AdjustmentKind`, the kind's `LineType`s, `ResponseDecision`, `OpenItemType`.
3. Required fields:
   - REMITTANCE: AWB or ORDER_NUMBER, and NET_AMOUNT or COD_AMOUNT.
   - BANK: BOOKING_DATE or VALUE_DATE, and either AMOUNT, or DEBIT and CREDIT with sign DEBIT_CREDIT (never both).
   - COURIER_RESPONSE: AWB and ACCEPTED_AMOUNT, plus DECISION or CLAIMED_AMOUNT (the decision is then derived:
     accepted 0 = REJECTED, accepted = claimed = ACCEPTED, else PARTIAL).
   - OPENING_TB: ACCOUNT_CODE, DEBIT, CREDIT.
   - OPENING_ITEMS: ACCOUNT_CODE, AMOUNT, ITEM_TYPE.
4. Statement values:
   - ACCOUNT_REF, OPENING_BALANCE and CLOSING_BALANCE are BANK only.
   - Every kind but BANK must read STATEMENT_REF.
   - BANK needs STATEMENT_REF or ACCOUNT_REF.
5. Totals belong to the kind:

   | Kind | Totals |
   |---|---|
   | REMITTANCE | LINE_COUNT, COD, FEES, the six fee types, VAT, NET |
   | BANK and OPENING_TB | LINE_COUNT, DEBIT, CREDIT |
   | COURIER_RESPONSE | LINE_COUNT, CLAIMED, ACCEPTED |
   | others | LINE_COUNT |

6. A DATA_COLUMN source that names a `field` needs that field bound.

The file checks run in the mapper against a concrete file (8.9): headers found, sheets and cells exist.

### 6.8 JSON Schema (draft 2020-12)

The Java records are the source of truth. This schema is the published form for the web mapper and for R3's AI
drafter, and it describes the stored form (`TemplateDslCodec.write`: no null or empty members). `TemplateDslTest`
checks that every manifest decodes, and section 13 adds a test that validates the manifests and the stored forms
against this schema. The schema cannot express three rules, which the records enforce:
- `data.firstRow` comes after the header rows.
- Each field is bound once.
- The separators differ.

```json
{
  "$schema": "https://json-schema.org/draft/2020-12/schema",
  "$id": "https://mizan.app/schemas/intake/template-dsl-1.json",
  "title": "Mizan intake template DSL, version 1",
  "type": "object",
  "additionalProperties": false,
  "required": ["dslVersion", "format"],
  "properties": {
    "dslVersion": {"const": 1},
    "format": {"enum": ["CSV", "XLSX", "MT940"]},
    "csv": {
      "type": "object", "additionalProperties": false,
      "properties": {
        "encoding": {"enum": ["AUTO", "UTF_8", "WINDOWS_1256"]},
        "delimiter": {"enum": ["COMMA", "SEMICOLON", "TAB", "PIPE"]}
      }
    },
    "sheet": {
      "type": "object", "additionalProperties": false,
      "properties": {"name": {"$ref": "#/$defs/sheetName"}, "position": {"type": "integer", "minimum": 1}},
      "oneOf": [{"required": ["name"]}, {"required": ["position"]}]
    },
    "header": {
      "type": "object", "additionalProperties": false, "required": ["firstRow", "rowCount"],
      "properties": {"firstRow": {"type": "integer", "minimum": 1}, "rowCount": {"enum": [1, 2]}}
    },
    "data": {
      "type": "object", "additionalProperties": false, "required": ["firstRow"],
      "properties": {"firstRow": {"type": "integer", "minimum": 2}, "end": {"enum": ["LAST_ROW", "FIRST_BLANK_ROW"]}}
    },
    "columns": {"type": "array", "items": {"$ref": "#/$defs/column"}},
    "valueMaps": {
      "type": "object", "propertyNames": {"$ref": "#/$defs/field"},
      "additionalProperties": {
        "type": "object", "minProperties": 1,
        "propertyNames": {"pattern": "\\S"}, "additionalProperties": {"type": "string", "pattern": "\\S"}
      }
    },
    "defaults": {
      "type": "object", "propertyNames": {"$ref": "#/$defs/field"},
      "additionalProperties": {"type": "string", "minLength": 1}
    },
    "numbers": {
      "type": "object", "additionalProperties": false,
      "properties": {
        "digits": {"enum": ["AUTO", "LATIN", "ARABIC_INDIC"]},
        "decimalSeparator": {"enum": ["DOT", "COMMA", "ARABIC"]},
        "thousandsSeparator": {"enum": ["NONE", "COMMA", "DOT", "SPACE", "ARABIC"]},
        "sign": {"enum": ["SIGNED", "PARENTHESES", "TRAILING_MINUS", "DEBIT_CREDIT"]}
      }
    },
    "dates": {"enum": ["YMD", "DMY", "MDY", "EXCEL_SERIAL_1900", "EXCEL_SERIAL_1904"]},
    "weightUnit": {"enum": ["KG", "GRAMS"]},
    "currency": {"type": "string", "pattern": "^[A-Z]{3}$"},
    "rowFilters": {"type": "array", "items": {"$ref": "#/$defs/rowFilter"}},
    "statement": {
      "type": "object",
      "propertyNames": {"enum": ["STATEMENT_REF", "STATEMENT_DATE", "PERIOD_START", "PERIOD_END", "ACCOUNT_REF",
                                 "CURRENCY", "OPENING_BALANCE", "CLOSING_BALANCE", "COUNTERPARTY_CODE"]},
      "additionalProperties": {"$ref": "#/$defs/valueSource"}
    },
    "totals": {
      "type": "object",
      "propertyNames": {"enum": ["LINE_COUNT", "COD_TOTAL", "FEES_TOTAL", "DELIVERY_FEE_TOTAL", "COD_FEE_TOTAL",
                                 "RETURN_FEE_TOTAL", "REFUSAL_FEE_TOTAL", "WEIGHT_SURCHARGE_TOTAL", "OTHER_FEE_TOTAL",
                                 "VAT_TOTAL", "NET_TOTAL", "DEBIT_TOTAL", "CREDIT_TOTAL", "CLAIMED_TOTAL",
                                 "ACCEPTED_TOTAL"]},
      "additionalProperties": {"$ref": "#/$defs/valueSource"}
    }
  },
  "allOf": [
    {
      "if": {"properties": {"format": {"const": "MT940"}}},
      "then": {"propertyNames": {"enum": ["dslVersion", "format", "currency"]}},
      "else": {"required": ["header", "data", "columns"], "properties": {"columns": {"minItems": 1}}}
    },
    {
      "if": {"properties": {"format": {"const": "CSV"}}},
      "then": {
        "not": {"required": ["sheet"]},
        "properties": {
          "statement": {"additionalProperties": {"not": {"required": ["sheet"]}}},
          "totals": {"additionalProperties": {"not": {"required": ["sheet"]}}}
        }
      }
    },
    {"if": {"properties": {"format": {"const": "XLSX"}}}, "then": {"not": {"required": ["csv"]}}}
  ],
  "$defs": {
    "sheetName": {"type": "string", "minLength": 1, "maxLength": 31, "pattern": "\\S"},
    "text": {"type": "string", "minLength": 1, "maxLength": 200, "pattern": "\\S"},
    "columnLetter": {"type": "string", "pattern": "^[A-Z]{1,3}$"},
    "cellRef": {"type": "string", "pattern": "^[A-Z]{1,3}[1-9][0-9]{0,6}$"},
    "headerPath": {"type": "array", "minItems": 1, "maxItems": 2, "items": {"$ref": "#/$defs/text"}},
    "labels": {"type": "array", "minItems": 1, "items": {"$ref": "#/$defs/text"}},
    "field": {
      "enum": ["AWB", "ORDER_NUMBER", "CARRIER_CODE", "EVENT_DATE", "STATUS", "RETURN_REASON", "LINE_TYPE",
               "ADJUSTMENT_KIND", "OPEN_ITEM_KEY", "WEIGHT", "ZONE", "COD_AMOUNT", "DELIVERY_FEE", "COD_FEE",
               "RETURN_FEE", "REFUSAL_FEE", "WEIGHT_SURCHARGE", "OTHER_FEE", "VAT", "NET_AMOUNT", "BOOKING_DATE",
               "VALUE_DATE", "AMOUNT", "DEBIT", "CREDIT", "BALANCE_AFTER", "BANK_REFERENCE", "TRANSACTION_CODE",
               "REFERENCE", "DESCRIPTION", "CURRENCY", "TICKET", "CLAIM_NUMBER", "DECISION", "REASON_CODE",
               "CLAIMED_AMOUNT", "ACCEPTED_AMOUNT", "RESPONSE_DATE", "ACCOUNT_CODE", "ACCOUNT_NAME", "ITEM_TYPE",
               "PROVIDER_CODE", "ITEM_STATEMENT_REF", "ITEM_PERIOD_START", "ITEM_PERIOD_END", "ITEM_DATE",
               "MONEY_ACCOUNT_CODE", "BANK_NAME"]
    },
    "column": {
      "type": "object", "additionalProperties": false, "required": ["field"],
      "properties": {
        "field": {"$ref": "#/$defs/field"},
        "header": {"$ref": "#/$defs/headerPath"},
        "column": {"$ref": "#/$defs/columnLetter"},
        "optional": {"type": "boolean"}
      },
      "oneOf": [{"required": ["header"]}, {"required": ["column"]}]
    },
    "rowFilter": {
      "oneOf": [
        {"type": "object", "additionalProperties": false, "required": ["filter"],
         "properties": {"filter": {"const": "SKIP_BLANK"}}},
        {"type": "object", "additionalProperties": false, "required": ["filter", "column", "labels"],
         "properties": {"filter": {"enum": ["SKIP_LABEL", "STOP_AT_LABEL"]},
                        "column": {"$ref": "#/$defs/columnLetter"}, "labels": {"$ref": "#/$defs/labels"}}}
      ]
    },
    "valueSource": {
      "oneOf": [
        {"type": "object", "additionalProperties": false, "required": ["source", "cell"],
         "properties": {"source": {"const": "CELL"}, "sheet": {"$ref": "#/$defs/sheetName"},
                        "cell": {"$ref": "#/$defs/cellRef"}}},
        {"type": "object", "additionalProperties": false, "required": ["source", "labelColumn", "label", "valueColumn"],
         "properties": {"source": {"const": "LABELED_VALUE"}, "sheet": {"$ref": "#/$defs/sheetName"},
                        "labelColumn": {"$ref": "#/$defs/columnLetter"}, "label": {"$ref": "#/$defs/text"},
                        "valueColumn": {"$ref": "#/$defs/columnLetter"}}},
        {"type": "object", "additionalProperties": false, "required": ["source", "pick"],
         "properties": {"source": {"const": "DATA_COLUMN"}, "field": {"$ref": "#/$defs/field"},
                        "header": {"$ref": "#/$defs/headerPath"}, "column": {"$ref": "#/$defs/columnLetter"},
                        "pick": {"enum": ["FIRST", "LAST", "MIN", "MAX"]}},
         "oneOf": [{"required": ["field"]}, {"required": ["header"]}, {"required": ["column"]}]},
        {"type": "object", "additionalProperties": false, "required": ["source", "cell", "part"],
         "properties": {"source": {"const": "DATE_RANGE_CELL"}, "sheet": {"$ref": "#/$defs/sheetName"},
                        "cell": {"$ref": "#/$defs/cellRef"}, "part": {"enum": ["FIRST", "SECOND"]}}},
        {"type": "object", "additionalProperties": false, "required": ["source", "part"],
         "properties": {"source": {"const": "FILE_NAME"},
                        "part": {"enum": ["STEM", "MONTH_START", "MONTH_END", "DATE"]}}},
        {"type": "object", "additionalProperties": false, "required": ["source", "value"],
         "properties": {"source": {"const": "CONSTANT"}, "value": {"$ref": "#/$defs/text"}}},
        {"type": "object", "additionalProperties": false, "required": ["source"],
         "properties": {"source": {"const": "ENTITY_OPENING_DATE"}}}
      ]
    }
  }
}
```

Example: the Swift CSV template (`intake/templates/swift-csv.json`, abridged):

```json
{
  "dslVersion": 1, "format": "CSV", "csv": {"encoding": "AUTO", "delimiter": "COMMA"},
  "header": {"firstRow": 1, "rowCount": 1}, "data": {"firstRow": 2, "end": "LAST_ROW"},
  "columns": [{"field": "AWB", "header": ["AWB"]}, {"field": "STATUS", "header": ["Status"]},
              {"field": "RETURN_REASON", "header": ["Return Reason"]}, {"field": "NET_AMOUNT", "header": ["Net Payable"]}],
  "valueMaps": {"STATUS": {"DELIVERED": "DELIVERED", "RETURNED": "RETURNED"},
                "RETURN_REASON": {"REFUSED": "REFUSED", "UNREACHABLE": "UNREACHABLE"}},
  "defaults": {"LINE_TYPE": "PARCEL"},
  "numbers": {"digits": "LATIN", "decimalSeparator": "DOT", "thousandsSeparator": "NONE", "sign": "SIGNED"},
  "dates": "YMD", "currency": "EGP",
  "rowFilters": [{"filter": "SKIP_BLANK"}, {"filter": "STOP_AT_LABEL", "column": "A", "labels": ["TOTAL"]}],
  "statement": {"STATEMENT_REF": {"source": "DATA_COLUMN", "header": ["Statement No"], "pick": "FIRST"},
                "PERIOD_START": {"source": "FILE_NAME", "part": "MONTH_START"}},
  "totals": {"LINE_COUNT": {"source": "LABELED_VALUE", "labelColumn": "A", "label": "TOTAL", "valueColumn": "C"}}
}
```

### 6.9 Layout fingerprint

SPEC: a hash of normalized header cells, sheet names and column count. One deterministic, versioned function computes
it for every file and every template, so a lookup is one equality.
1. **Data sheet.** CSV: the file. XLSX: among the visible sheets, the one with the most non-blank rows (the first one
   on ties).
2. **Header row.** Look at rows 1-30 of the data sheet. Take the row with the most non-blank cells among rows where
   every non-blank cell is text (not a number or a date after canonicalization). Ties go to the first such row.
   - The next row is a second header row when it is also all text and the first row has merged cells, or has blanks
     under which the next row has text.
3. **Signature.** The text is `layout/1`, `format`, the normalized names of all visible sheets in workbook order
   (U+001F-separated), the header row number(s), the column count (last non-blank header cell), and the header cells.
   Each cell goes through `normalizeForMatch`; blanks are empty, cells are U+001F-separated and rows U+001E-separated.
   The parts are joined with `\n`. MT940 uses `layout/1\nMT940\n{BIC of the sender block, or empty}`.
4. `fingerprint` = hex SHA-256 of the UTF-8 signature.

Properties:
- A template's fingerprint is the fingerprint of the file it was installed, mapped or previewed with. It is never
  derived from the DSL, so the DSL's header position and the detector do not have to agree.
- The Swift CSV rev1 and rev2 have the same fingerprint. Nile V1 and Nile V2 differ (sheets, two-row header). Swift's
  statement and claim-response CSVs differ.
- Changing the algorithm means `layout/2`: a one-off job re-fingerprints the templates from their stored preview or
  sample documents.

### 6.10 Seed templates (`intake/templates/*.json`, `TemplateManifest`)

A manifest is `{name, kind, counterpartyCode, sampleFile, seedInstalls, dsl}`. The seed lane installs every manifest
with `seedInstalls = true` through `IntakeApi.installActiveTemplate` with the generator's sample bytes. Nile V2 is
the reference answer for tour step 6 and is never installed. `TemplateDslTest` checks that every manifest decodes
strictly, passes the kind rules, round-trips and names its generator file.

| Manifest | Kind | Counterparty | Sample (generator 2) | Layout facts | Oracle |
|---|---|---|---|---|---|
| `swift-csv` | REMITTANCE | SWIFT | `swift-statement-2026-10.csv` | 3.1: English headers, `TOTAL` footer (C count, I..O sums), STATUS + RETURN_REASON, period from the file name | SUMMARY_TOTALS |
| `nile-xlsx-v1` | REMITTANCE | NILE | `nile-statement-2026-11-01.xlsx` | 3.2: sheet `كشف حساب`, Arabic headers, labelled summary rows A->B, DMY | SUMMARY_TOTALS |
| `nile-xlsx-v2` (not installed) | REMITTANCE | NILE | `nile-statement-2026-11-26.xlsx` | 3.3: `تفاصيل الشحنات`, two-row merged headers, Arabic-Indic digits, parentheses, summary sheet `ملخص` B1..B8 | SUMMARY_TOTALS |
| `shiphub-xlsx` | REMITTANCE | SHIPHUB | `shiphub-statement-2026-11-01.xlsx` | 3.4: header row 8, carrier column, cells B2/B4/B5/B6, `TOTAL` footer | SUMMARY_TOTALS |
| `pcb-xlsx` | BANK | PCB | `pcb-statement-2026-11.xlsx` | 3.5: `كشف الحساب`, header row 7, مدين/دائن, account B4, period range B5, currency D5, opening and closing balance rows | SUMMARY_TOTALS (balances + movement totals) |
| `dtb-mt940` | BANK | DTB | `dtb-statement-2026-11.mt940` | 3.6: built-in MT940 parser | SUMMARY_TOTALS (`:60F:`/`:62F:`) |
| `swift-claim-response-csv` | COURIER_RESPONSE | SWIFT | `swift-claim-response.csv` | 3.7: ticket as statement ref, response dates as period | SUMMARY_TOTALS |
| `golive-opening-tb` | OPENING_TB | - | `opening-tb.csv` | 3.8: ref = file stem, dates = entity opening date | GOLIVE_TIE_OUT |
| `golive-pending-cod` | OPENING_ITEMS | - | `opening-items-swift-pending-cod.csv` | ITEM_TYPE default PENDING_COD | GOLIVE_TIE_OUT |
| `golive-remittance-in-transit` | OPENING_ITEMS | - | `opening-items-swift-remittance-in-transit.csv` | REMITTANCE_IN_TRANSIT | GOLIVE_TIE_OUT |
| `golive-bank-balances` | OPENING_ITEMS | - | `opening-items-bank-balances.csv` | BANK_BALANCE | GOLIVE_TIE_OUT |

## 7. Baseline and lexicon

The baseline is the deterministic step between "no template" and "the mapper". AI is off in R1, and R3 adds the AI
draft as another source. It runs once per file when the lookup fails. For MT940 it drafts `{dslVersion: 1, format:
MT940}` with kind BANK and the hinted counterparty, if any; the steps below are for CSV and XLSX. It uses
`intake/baseline/lexicon.json` (`lexiconVersion` 1). All texts compare after `normalizeForMatch`.

Lexicon:
- `ignoredHeaders` (`#`, `No`, `م`, ...)
- `footerLabels` (`TOTAL`, `الإجمالي`, ...)
- per kind:
  - `fields`: header synonyms per canonical field
  - `statementColumns`: data columns that carry the statement ref or date
  - `statementLabels`: labelled cells
  - `totalLabels`
- global `valueMaps` (STATUS, RETURN_REASON, LINE_TYPE, ADJUSTMENT_KIND, DECISION).

Algorithm:
1. Take the data sheet and header row of the fingerprint detector (6.9). A two-row header ends the baseline ("needs
   the mapper"). This is deliberate: tour step 6's Nile V2 layout must reach the mapper.
2. **Kind.** Use the hint, else every kind with a lexicon block. A kind qualifies when every non-blank header cell is a
   synonym of one of its fields (or of a statement column) or an ignored header, and the kind's required fields (6.7)
   are covered. Exactly one kind must qualify, else stop.
3. **Bindings.** Bind each matched field by its header text, with `optional` false. `header` is the detected row,
   `data.firstRow` the next row, and `sheet` names the data sheet when it is not the first sheet.
4. **Types.** Read the first 50 data rows:
   - digits: LATIN or ARABIC_INDIC when only one set appears, else AUTO
   - separators: from the amount cells
   - sign: PARENTHESES when `(...)` appears, TRAILING_MINUS when `...-` appears, DEBIT_CREDIT when DEBIT and CREDIT
     are bound, else SIGNED
   - dates: text dates try YMD, then DMY, then MDY; a format wins when it reads every date cell and is unambiguous. A
     DMY/MDY tie goes to DMY (Egyptian files). Native date cells need no format.
5. **End and filters.** SKIP_BLANK, plus STOP_AT_LABEL on column A when a footer label appears in column A below the
   data. The end is FIRST_BLANK_ROW when a blank row precedes that footer, else LAST_ROW.
6. **Statement values.**
   - `statementColumns` give DATA_COLUMN FIRST.
   - `statementLabels` give LABELED_VALUE: the first non-blank cell to the right of the label, in column order.
   - The period falls back to FILE_NAME MONTH_START/MONTH_END when the name has a `yyyy-MM` token, else to the line
     dates (6.6).
7. **Totals.**
   - `totalLabels` give LABELED_VALUE.
   - In the footer row, each bound amount column gives its total: COD_TOTAL, NET_TOTAL, VAT_TOTAL, the fee totals,
     DEBIT/CREDIT_TOTAL, CLAIMED/ACCEPTED_TOTAL.
   - An integer under the AWB column gives LINE_COUNT.
8. **Value maps.** For each CODE field, take the lexicon entries for the values seen. An unseen status text stops the
   baseline.
9. The DSL must pass `TemplateDslRules`. A DRAFT is then created with source BASELINE and the author set to the
   tenant's system user, and the DRAFT is previewed on the file (8.9). It never activates itself: the import center
   shows "Suggested template", and a human activates it through 8.10.

`BaselineLexiconTest` checks the lexicon:
- every name is a canonical field, statement field or total of its kind
- no synonym is ambiguous within a kind
- every clean, installed layout (Swift, Nile V1, ShipHub, PCB, claim response, go-live) has its headers, statement
  columns and value maps covered with the same codes as its manifest
- Nile V2's child headers are not covered

## 8. Flows

### 8.1 Upload (`POST /api/import-files`, `IntakeApi.upload`)
The request is multipart `file` plus the optional form fields or query parameters `kind` and `counterpartyPartyId`.
`Idempotency-Key` is required: the platform interceptor gives 400 `idempotency_key_required` and 422
`idempotency_key_reused`.
1. **Validate the request.**
   - no `file` part: 400 `validation_failed` (field `file`; the platform must map a missing part like a missing
     parameter, section 15)
   - empty: 400 `empty_file`
   - over 25 MB: 413 `payload_too_large` (the multipart limit answers before the controller runs, section 15)
   - `kind` not supported in R1: 422 `kind_not_supported`
   - `counterpartyPartyId` not a party of the tenant: 422 `counterparty_unknown`
2. **Dedupe.** Stream the part once, computing SHA-256 and size. If a non-REJECTED file with that SHA-256 exists in the
   entity, answer 200 `ImportFileUploadResponse(file = existing, duplicateOf = existing.id)`. Nothing is stored or
   audited. This is tour step 5's duplicate upload.
3. **Store.** `Documents.store(NewDocument(entity, UPLOAD, "intake.import_file", fileId, fileName, contentType),
   bytes)`. Then insert `import_file` (UPLOADED, the hints, `uploaded_by` = principal, times from `AppClock`).
   `enqueue(intake.process-file, ProcessFile(fileId))`. Audit `import_file.uploaded`. Publish SSE `UPLOAD`.
4. **Race.** A unique violation on the dedupe index means a concurrent identical upload won. The handler re-selects
   and answers 200 with `duplicateOf`.
5. Answer 201 `ImportFileUploadResponse(file, null)`.

The Java path (seed, other modules) skips steps 1 and 4-5 and returns `UploadOutcome(fileId, state, duplicate)`. Its
hints are checked in the pipeline (KIND_NOT_SUPPORTED, HINT_MISMATCH).

### 8.2 Job `intake.process-file` (payload `ProcessFile`)
- Each run locks the file (`select ... for update`), performs the step for its current state, and enqueues the next
  run in the same transaction with `enqueueOnce(type, "{fileId}:{state}", payload)`. Each step therefore commits on
  its own and the SSE progress is real.
- A re-delivered run finds the state already advanced and does nothing.
- The steps are: UPLOADED (scan), SCANNED (lookup), TEMPLATE_FOUND (parse, oracle, statement, publish: one
  transaction, because the lines live only in memory until the statement is written).
- NEEDS_MAPPING, UNVERIFIED, VERIFIED-with-PENDING-statement and the final states end the chain.
- A thrown exception rolls back the step and retries with the platform's backoff (8 attempts, then DEAD). A
  content-level failure is never thrown: it becomes REJECTED.

### 8.3 Scan and hardening (UPLOADED -> SCANNED | REJECTED)
Read the document (`Documents.read`) and sniff the bytes:

| Bytes | Format |
|---|---|
| `PK\3\4` with `[Content_Types].xml` and `xl/workbook.xml` | XLSX |
| a `vbaProject.bin` part (macro workbook) | UNSAFE_CONTENT |
| the CFB header `D0 CF 11 E0` (legacy XLS or encrypted OOXML) | UNSUPPORTED_FORMAT |
| text with `:20:`, `:25:`, `:60F:`/`:60M:` and `:62F:`/`:62M:` tags (optional `{1:` blocks) | MT940 |
| text without NUL bytes in the first 8 KB, valid UTF-8 or decodable as Windows-1256, with a delimiter on line 1 | CSV |
| anything else (PDF, images) | UNSUPPORTED_FORMAT |

XLSX hardening:
- POI `ZipSecureFile`: minimum inflate ratio 0.01, entries at most 1,000, entry size at most 100 MB, total
  uncompressed at most 200 MB.
- Any XML part with `<!DOCTYPE`: UNSAFE_CONTENT. Parsers are POI's `XMLHelper` secure factories, with external
  entities and DTDs off.
- External links and DDE are never resolved. Formulas are never evaluated: the cached value is read.

Caps on every format: 200,000 rows, 200 columns, 32 KB per cell. Past them: UNSAFE_CONTENT.

Then compute the fingerprint (6.9) and set `format`, `fingerprint`, SCANNED. Audit and send SSE `SCAN`.

### 8.4 Template lookup (SCANNED -> TEMPLATE_FOUND | NEEDS_MAPPING | REJECTED)
1. `select ... from intake.import_template where tenant_id = :t and fingerprint = :fp and state = 'ACTIVE'`. There is
   at most one.
2. If found:
   - its kind not supported: KIND_NOT_SUPPORTED
   - a `kind` hint differs: HINT_MISMATCH
   - a counterparty hint differs from a non-null template counterparty: HINT_MISMATCH
   - otherwise set `template_id/version`, fill `kind` and `counterparty_party_id` from the template when they are
     null, and go to TEMPLATE_FOUND
3. If none: NEEDS_MAPPING, and run the baseline (section 7). Its DRAFT, if any, is listed in the file's `drafts`.
   SUSPENDED templates of the fingerprint are listed there too.
4. Audit and send SSE `TEMPLATE_LOOKUP`.

### 8.5 Parse (TEMPLATE_FOUND -> PARSED)
- **CSV.** commons-csv, RFC 4180: quoted fields, embedded newlines, CRLF or LF. BOM stripped. Encoding per `csv`.
- **XLSX.** POI event API in two passes over `XSSFReader`:
  - Pass 1 reads the workbook (sheet names, visibility, `date1904`), styles (date formats), the shared strings
    (read-only table) and, per sheet, the merged regions and dimension. `mergeCells` come after `sheetData` in the
    sheet XML, which is why there is a first pass.
  - Pass 2 streams the rows of the data sheet (and the sheets that value sources name) with merged regions known.
  - Numbers keep their exact decimal text (`BigDecimal` from the raw value, never `double` arithmetic). Date cells
    become `LocalDate` with the workbook's 1900 or 1904 system.
- **MT940.** Built-in tag parser:
  - `:25:` gives ACCOUNT_REF
  - `:28C:` gives the statement number
  - `:60F:`/`:60M:` give the opening balance and date
  - `:61:` gives the value date, booking date, D/C mark, amount, transaction type and references; the `:86:` that
    follows is the narration
  - `:62F:`/`:62M:` give the closing balance
  - The statement ref is the `:20:` reference. The period runs from the opening to the closing balance dates.
- Rows become canonical lines through the template (6.2-6.6). Statement values are read and derived (6.6).
- Row errors or a missing required statement value lead to PARSED and then REJECTED with PARSE_ERRORS (drift when the
  template is ACTIVE). Zero lines lead to PARSED and then NO_LINES.
- Audit and send SSE `PARSE`.

### 8.6 Canonical lines, keys and hashes
- **`line_key`** (the identity used to diff revisions):

  | Line type | Key |
  |---|---|
  | PARCEL | `AWB:{awb_normalized}`, else `ORDER:{reference_normalized}` |
  | ADJUSTMENT | `ADJ:{adjustmentKind}:{reference_normalized \| description_normalized \| "-"}` |
  | CREDIT, DEBIT | `{line_type}:{txn_date}:{amount_minor}:{normalized bank reference \| customer reference \| ""}` |
  | RESPONSE | `AWB:{awb_normalized}` |
  | TB | `ACCOUNT:{accountCode}` |
  | PENDING_COD | `PENDING_COD:{awb_normalized}` |
  | REMITTANCE_IN_TRANSIT, PROVIDER_PAYABLE | `{type}:{providerCode}:{statementRef}` |
  | BANK_BALANCE | `BANK_BALANCE:{moneyAccountCode}` |

  A repeated key within a statement gets `#2`, `#3`, ... in `line_no` order.
- **Canonical JSON.** The `payload` member with `lineNo` removed, properties sorted by name, nulls omitted, no
  whitespace, numbers as integers, dates as ISO `yyyy-MM-dd`, map entries sorted by key.
- **`line_hash`** = hex SHA-256 of the canonical JSON.
- **`lines_hash`** = hex SHA-256 of the sorted line hashes joined by `\n`. Two parses are equivalent exactly when their
  `lines_hash` are equal (PRODUCT 5.1: the mapper's template and the AI's must give the same canonical lines).
- **Write.** Lines are written with the statement:
  - `create temp table statement_line_stage (like intake.statement_line) on commit drop`
  - `COPY ... FROM STDIN` (pgjdbc `CopyManager` on the transaction's connection, CSV encoding of the columns)
  - `insert into intake.statement_line select * from statement_line_stage`, so RLS `WITH CHECK` applies to every row

### 8.7 Statement, business key and revisions (PARSED -> VERIFIED | UNVERIFIED | REJECTED)
1. Run the oracle (section 5). A REJECTED outcome ends the step (drift: 5.5).
2. **Counterparty.** Resolve it in this order:
   - the template's counterparty
   - the COUNTERPARTY_CODE value (`Parties.findByCode`)
   - the upload hint

   Two that disagree: HINT_MISMATCH. None, and the kind requires one: COUNTERPARTY_UNKNOWN.
3. **Lock the chain.** `select ... from intake.statement where (tenant, entity, kind, counterparty, statement_ref,
   period_start, period_end) = (...) and state <> 'REJECTED' order by revision for update`.
4. Let latest be the highest revision:
   - none: revision 1
   - latest PENDING: REVISION_PENDING
   - latest `lines_hash` equal to the new one: SAME_CONTENT. The file page links the existing statement.
   - otherwise: revision = latest + 1, `supersedes_statement_id` = latest
5. **Insert.** Insert the statement and its lines (8.6). It is PENDING when the file is UNVERIFIED, or when the latest
   is BANKED or CLOSED. It is PUBLISHED otherwise (8.8).
6. **Approvals.**
   - PENDING with a BANKED or CLOSED latest: open STATEMENT_REVISION (8.12) unless the file still needs its spot
     check. In that case the spot check goes first.
   - UNVERIFIED: a user with `intake:upload` opens the spot check from the file page (8.12). It is not opened
     automatically, because a person must look at the rows.
7. A unique violation on the business key (concurrent re-issue) retries the job.
8. Audit and send SSE `ORACLE`.

### 8.8 Publish
In the transaction that makes the statement PUBLISHED, whether at process-file or at the last approval:
1. Set `published_at = AppClock.instant()`. Move the file to PUBLISHED.
2. `enqueueOnce(kind.publishJobType(), "{jobType}:{statementId}", StatementPublished(statementId, entityId, kind,
   counterpartyId, revision, supersedesStatementId))`.
3. Predecessor:
   - REMITTANCE: settlement supersedes it after applying the difference, so it can read BANKED first (settlement 12 d).
   - BANK, COURIER_RESPONSE, OPENING_TB, OPENING_ITEMS: intake moves it to SUPERSEDED here, with actor SYSTEM (D13).
4. Audit `statement.published` and `import_file.published`. Send SSE `PUBLISH`.

Tour step 7, using the generator's facts:
- Swift October rev1 (172 lines, net 75,800.97, dated 9 Nov) is POSTED when rev2 arrives (173 lines, net 76,191.05,
  dated 16 Nov).
- rev2 publishes as revision 2 without approval.
- The diff (8.13) shows 1 added (SW40320533), 3 changed (two COD-fee corrections and SW40319960's amount) and 169
  unchanged. The net delta is +390.08.
- Settlement posts only the difference and requests rev1 POSTED -> SUPERSEDED.
- PCB's 19 Nov credit (step 8) banks rev2.

### 8.9 Mapping and preview (`POST /api/import-files/{id}/mapping`, `templates:author`)
1. **The file.** It must be visible (404 `import_file_not_found`).
   - While the pipeline owns it (UPLOADED, SCANNED, TEMPLATE_FOUND, PARSED): 409 `file_busy`.
   - REJECTED at the scan (UNSUPPORTED_FORMAT, UNSAFE_CONTENT: no format or fingerprint): 409 `file_unreadable`.
   - Any other state can be mapped: NEEDS_MAPPING (the usual case), REJECTED after the scan (a sample for fixing a
     suspended template), or VERIFIED, UNVERIFIED and PUBLISHED (a new version of a working layout).
   - An MT940 file is mapped with the MT940 DSL (`{dslVersion: 1, format: MT940}`).
2. **The body.** It is `TemplateMappingRequest`:
   - bean validation: 400 `validation_failed`
   - DSL structure: 400 `malformed_request`
   - kind rules: 422 `invalid_template` with `errors[{path, message}]`
   - the kind not supported: 422 `kind_not_supported`
3. **File checks** (422 `invalid_template`, with paths):
   - every required binding's header path exists in the file's header rows
   - every named sheet and cell exists
   - every DATA_COLUMN source binds
4. **Persist.** `draftTemplateId`: that template must be DRAFT (409 `template_not_draft`). Replace `dsl`, `name`,
   `kind`, `counterparty_party_id` and `fingerprint`, set `author_id` to the editor, then `version + 1`. Audit
   `template.updated` and answer 200.
   - `baseTemplateId`: a new DRAFT in that family, version = max + 1.
   - Neither: a new family, version 1. Audit `template.drafted` and answer 201.
   - Both: 400 `validation_failed`. An unknown id: 404 `template_not_found`.
   - Either way the fingerprint is the file's.
5. **Preview.** Run parse and oracle on the file in memory. No statement or line rows are written.
   - Store the `preview_*` columns, with `preview_report` = the `TemplatePreviewView` without ids:
     - header values (`StatementHeaderView`)
     - oracle report and outcome
     - the first 50 row errors and 20 sample lines
     - `linesHash` and warnings
   - Answer `TemplateMappingResponse(template, preview)`.
   - A new preview clears `spot_check_passed_at`.
6. The file does not move. It moves when a template with its fingerprint is activated (8.10).

### 8.10 Activation (`POST /api/templates/{id}/activate`, `templates:activate`, If-Match)
1. The template must be in the tenant (404 `template_not_found`). A missing If-Match gives 428 `if_match_required`
   (the platform's convention, platform.md 11). A mismatch gives 412 `stale_version`.
2. **Guards.**
   - state DRAFT or SUSPENDED, else 409 `invalid_transition`
   - SUSPENDED: a `reason` is required, else 400 `validation_failed` (field `reason`)
   - kind supported (422 `kind_not_supported`)
   - a preview exists, with outcome VERIFIED, or UNVERIFIED with `spot_check_passed_at` set; else 409
     `template_not_verified`
   - `previewed_at >= updated_at`, and for SUSPENDED also `>= suspended_at`; else 409 `preview_stale`
   - no ACTIVE template of another family with the same fingerprint, else 409 `fingerprint_in_use`
3. **Lock** the family's rows (`for update`).
   - The previous ACTIVE or SUSPENDED version and older DRAFTs of the family go to RETIRED (`retired_at`).
   - This version goes to ACTIVE (`activated_by`, `activated_at`, `version + 1`).
   - A unique violation means another activation won: 409 `template_activation_conflict`.
4. **Resume waiting files.** `enqueueOnce("intake.resume-waiting-files", "{templateId}:{version}", {templateId})`.
   This internal job runs as SYSTEM with every entity of the tenant bound, so it also reaches files outside the
   activator's entity scope (the layout is tenant-wide).
   - It does nothing when the template is no longer ACTIVE.
   - Otherwise it locks every NEEDS_MAPPING file with the template's fingerprint and moves it to TEMPLATE_FOUND with
     this template and version. Audit `import_file.template_found` with `activatedBy`.
   - It then enqueues the process-file run of each file.
5. Audit `template.activated` (`{reason}`) and `template.retired`. Answer `ImportTemplateView` with `ETag`.

### 8.11 Job `intake.transition-statement` (payload `TransitionStatement`)
The record constructor already refuses moves a consumer may not request (`canBeMovedByConsumerTo`). The handler:
1. Load and lock the statement (`for update`) in the job's tenant. Missing: fail (retry). The publishing transaction
   committed before the consumer job ran, so this means a bad payload, and the job ends DEAD.
2. Branch on the current state:

   | Current state | Effect | Audit |
   |---|---|---|
   | = `to` | no-op (idempotent re-delivery) | none |
   | = `from` | `update ... set state = :to, state_changed_at = :now, version = version + 1 where id = :id and state = :from` | `statement.state_changed` `{from, to, actorKind, reason}` with the requester's actor kind |
   | SUPERSEDED, or `from` not reachable from it (it moved past `from`) | no-op | `statement.transition_ignored` `{from, to, current}` |
   | `from` reachable from it (an earlier transition is still queued) | throw: retried with backoff, DEAD after 8 attempts | none |

3. Settlement's ordered pairs, such as `(PUBLISHED, MATCHED)` then `(MATCHED, POSTED)`, work in any delivery order.

### 8.12 Spot checks and approval handlers

**Opening a spot check** (`POST /api/import-files/{id}/spot-check`, `intake:upload`):

| Case | Body | Condition | Approval subject | Records |
|---|---|---|---|---|
| A, pipeline | none | the file is UNVERIFIED with a PENDING statement | the import file | the file's template version, `file.spot_check_request_id` |
| B, mapper | `{templateId}` | a DRAFT or SUSPENDED template whose last preview is this file with outcome UNVERIFIED | the template version | that template version, `template.spot_check_request_id` |

- A case that does not hold gives 409 `spot_check_not_applicable`.
- An open request is answered 200 as-is. Otherwise:
  ```
  Approvals.openForReview(new OpenApproval(file.entityId, "SPOT_CHECK", subjectId, makerId = template.author_id,
      amount = null, summary, payload {scope: FILE|TEMPLATE, importFileId, templateId, templateVersion, rows}))
  ```
  and 201 with `SpotCheckView`. `openForReview` never auto-approves: a person must look at the rows.
- The maker is the template's author (V40 `author_id`), not the person who opened the check. The platform's
  maker-checker rule therefore refuses the author as decider (409 `maker_cannot_decide`, backed by the MZ004 trigger).
  This is the segregation of duties PRODUCT asks for. A mapping update makes the editor the author (8.9).
- The 5 rows are the line numbers with the smallest SHA-256 of `{sha256Hex}:{lineNo}`: deterministic and auditable.
  All lines are used when there are fewer than 5.
- `SpotCheckRowView` shows the raw cells next to the parsed `StatementLineView`.

**`SpotCheckApprovalHandler`** (subjectType `SPOT_CHECK`, defaultPermission `intake:spotcheck`):
- `beforeDecision`: a changed template version, or a moved file (no longer UNVERIFIED, or no longer the template's
  preview), gives 409 `spot_check_stale`.
- `onApproved`:
  - case A: if the statement's predecessor is now BANKED or CLOSED, open STATEMENT_REVISION and wait. Otherwise
    publish (8.8). Audit `import_file.spot_check_approved`.
  - case B: set `template.spot_check_passed_at`. Audit `template.spot_check_passed`.
- `onRejected`:
  - case A: the file goes REJECTED (SPOT_CHECK_REJECTED), the statement goes REJECTED, and the ACTIVE template goes
    SUSPENDED (its rows were misread).
  - case B: clear the template's spot check. The DRAFT stays.

**`StatementRevisionApprovalHandler`** (subjectType `STATEMENT_REVISION`, subject = the PENDING revision,
defaultPermission `statements:approve-revision`):
- It is opened with `Approvals.openForReview` (PRODUCT 4.1: a revision of a BANKED statement always needs the finance
  manager). The maker is the uploader. The amount is `Money(|computed net - the predecessor's computed net|,
  currency)`, so policies can tier on the size of the change. The payload is the `DiffSummaryView`.
- `beforeDecision`: the statement must still be PENDING and its predecessor still the latest, else 409
  `revision_stale`. Maker-checker is the platform's (409 `maker_cannot_decide`).
- `onApproved`: publish (8.8).
- `onRejected`: statement REJECTED, file REJECTED (REVISION_REJECTED).

### 8.13 Reads
- **`GET /api/import-files`** (`intake:read`) gives `PageResponse<ImportFileView>`.
  - Filters: `state` (repeatable), `kind`, `counterpartyPartyId`, `q` (file name contains, normalized),
    `page` (from 0), `size` (1-200, default 50).
  - Scope: the current entity. Order: `uploaded_at desc, id desc`.
- **`GET /api/import-files/{id}`** gives `ImportFileDetail` with `ETag` (404 `import_file_not_found`):
  - the file
  - the oracle report and the row errors (the first 200)
  - the template ref
  - `drafts`: DRAFT and SUSPENDED templates with the file's fingerprint or previewed on it
  - the spot check (`Approvals.findPending`, else the last one)
  - `lastPreview`
- **`GET /api/import-files/{id}/grid?sheet&fromRow`** gives `ImportFileGrid`. It reads the stored document again
  (8.5, cached values only):
  - 200 rows from `fromRow` (default 1) of `sheet` (default the first visible sheet; 404 `sheet_not_found`), at most
    100 columns. CSV and MT940 have one unnamed sheet; an MT940 row is one raw text line in column A.
  - each cell as `{column, value (raw text), canonical, type}`
  - the sheet list with visibility, the merged regions, and `truncated`
  - a file REJECTED at the scan gives 409 `file_unreadable`
  - Cell text is data and is never evaluated. Exports of these values must escape `= + - @` (CSV-injection safety).
- **`GET /api/statements`** gives `PageResponse<StatementView>`.
  - Filters: `kind, counterpartyPartyId, state` (repeatable), `from, to` (statement date), `q` (statement ref or key
    prefix), `includePending` (PENDING and REJECTED from the base table), `page/size`.
  - Order: `statement_date desc, id desc`. `supersededByStatementId` comes from the successor.
- **`GET /api/statements/{id}?cursor&limit`** gives `StatementDetail` (404 `statement_not_found`, also for the diff):
  - the header with `ETag`, and the declared and computed totals
  - `CursorPage<StatementLineView>` keyset on `line_no`: `cursor` = base64url of the last `line_no`, `limit` 1-500,
    default 200; a bad cursor gives 400 `invalid_cursor`
- **`GET /api/statements/{id}/diff?against&change&cursor&limit`** gives `StatementDiffView`.
  - It compares with the predecessor, or with `against`, which must be a revision of the same business key (409
    `not_a_revision`).
  - No predecessor and no `against`: 409 `no_previous_revision`.
  - Lines match on `line_key`: ADDED, REMOVED, or CHANGED when the `line_hash` differs. Field changes are JSON
    pointers into `payload` with before and after values.
  - The summary has the counts, `netDeltaMinor` and `currency`. The `change` filter applies, and paging is keyset on
    `line_key`.

### 8.14 SSE progress
- `IntakeWebConfiguration` declares the topic `EventTopic.requiring("ingestion", "intake:read")`.
- After each step commits, `EventHub.publish("ingestion", "file", IngestionProgress(fileId, state, step, progress))`
  runs afterCommit, with progress UPLOAD 5, SCAN 20, TEMPLATE_LOOKUP 35, PARSE 60, ORACLE 80, PUBLISH 100.
- A stop (NEEDS_MAPPING, UNVERIFIED, PENDING, REJECTED) sends the reached state with progress 100.
- Tour step 8 shows it for the PCB upload.

## 9. Interfaces

### 9.1 Java API (`app.mizan.intake`, the module's public package)
- **Enums.**
  - `StatementKind`: `supportedInR1()`, `publishJobType()`, `requiresCounterparty()`, `lineTypes()`
  - `LineType`
  - `ImportFileState`, `StatementState` (`next()`, `canMoveTo`, `canBeMovedByConsumerTo`, `isPublished`,
    `revisionNeedsApproval`)
  - `OracleMethod` (`requiresSpotCheck`)
  - `FeeType`, `RemittanceStatus`, `ReturnReason`, `AdjustmentKind`, `ResponseDecision`
  - `OpenItemType` (`lineType()`)
- **`CanonicalLine`.** A sealed interface with a `"kind"` JSON discriminator. Projections: `lineNo, lineType, currency,
  amountMinor, txnDate, valueDate, reference, awb, carrierCode, description`.

  | Record | Components | Derived |
  |---|---|---|
  | `RemittanceLine` | `lineNo, lineType, awb, orderNumber, carrierCode, eventDate, status, returnReason, statusText, currency, codMinor, fees (Map<FeeType, Long>), vatMinor, netMinor, weightGrams, zone, adjustmentKind, adjustmentReference, openItemKey, description` | `feesTotalMinor`, `feeMinor`, `identityNetMinor` |
  | `BankLine` | `lineNo, bookingDate, valueDate, currency, amountMinor, narration, customerReference, bankReference, transactionCode, balanceAfterMinor` | |
  | `CourierResponseLine` | `lineNo, ticket, claimNumber, awb, decision, reasonCode, currency, claimedMinor, acceptedMinor, responseDate, note` | decision when null; `identityHolds` |
  | `OpeningTbLine` | `lineNo, accountCode, accountName, currency, debitMinor, creditMinor` | amount = debit - credit |
  | `OpeningItemLine` | `lineNo, itemType, accountCode, providerCode, awb, orderNumber, statementRef, periodStart, periodEnd, moneyAccountCode, bankName, itemDate, currency, amountMinor, openItemKey` | |

- **Job payloads.**
  - `StatementPublished(statementId, entityId, kind, counterpartyId, revision, supersedesStatementId)`, with
    `consumerJobType()`
  - `TransitionStatement(statementId, from, to, actorKind, reason)`
  - `ProcessFile(importFileId)`
  - `IntakeJobs`: the type literals
- **`IntakeApi`** (bean; until the build phase `UnimplementedIntakeApi` answers 501):
  - `upload(FileUpload)` returns `UploadOutcome`. It is for the seed and for in-process callers: no HTTP, but the same
    pipeline and dedupe.
  - `installActiveTemplate(TemplateInstall)` returns `InstalledTemplate`. The seed uses it. It validates the DSL for
    the kind, fingerprints the sample, parses the sample and runs the oracle on it (a VERIFIED tier is required, else
    `IllegalArgumentException`), and inserts version 1 ACTIVE with source SEED and the system user as author. It is
    idempotent per fingerprint.

### 9.2 REST endpoints (SPEC 5.4; `IntakeWebContractIT` pins paths, permissions, 403/501 and the OpenAPI headers)

| Endpoint | Permission | Body / params | Answers |
|---|---|---|---|
| `POST /api/import-files` | `intake:upload` | multipart `file`; `kind?`, `counterpartyPartyId?`; `Idempotency-Key` | 201 / 200 `ImportFileUploadResponse` (8.1) |
| `GET /api/import-files` | `intake:read` | `state*, kind, counterpartyPartyId, q, page, size` | `PageResponse<ImportFileView>` |
| `GET /api/import-files/{id}` | `intake:read` | | `ImportFileDetail` |
| `GET /api/import-files/{id}/grid` | `intake:read` | `sheet, fromRow` | `ImportFileGrid` |
| `POST /api/import-files/{id}/mapping` | `templates:author` | `TemplateMappingRequest` | 201 / 200 `TemplateMappingResponse` (8.9) |
| `POST /api/import-files/{id}/spot-check` | `intake:upload` | optional `SpotCheckRequest{templateId}` | 201 / 200 `SpotCheckView` (8.12) |
| `POST /api/templates/{id}/activate` | `templates:activate` | `If-Match`; optional `ActivateTemplateRequest{reason <= 500}` | `ImportTemplateView` + `ETag` (8.10) |
| `GET /api/templates` | `intake:read` | `state*, kind, counterpartyPartyId, familyId, page, size` | `PageResponse<ImportTemplateView>`; ACTIVE first, then name, version |
| `GET /api/statements` | `intake:read` | `kind, counterpartyPartyId, state*, from, to, q, includePending, page, size` (`*` repeatable; `size` 1-200, default 50) | `PageResponse<StatementView>` |
| `GET /api/statements/{id}` | `intake:read` | `cursor, limit` | `StatementDetail` + `ETag` |
| `GET /api/statements/{id}/diff` | `intake:read` | `against, change, cursor, limit` | `StatementDiffView` |

Permissions (`IntakePermissions`, all of module `intake`):
- `intake:read`
- `intake:upload`
- `templates:author`
- `templates:activate`
- `intake:spotcheck` (approval)
- `statements:approve-revision` (approval)

Approval decisions go through the platform's `POST /api/approval-requests/{id}/decisions`. Every endpoint works on the
current entity, and RLS fences the rest.

### 9.3 Jobs, events, documents
- **Handled:**
  - `intake.process-file` (`ProcessFile`)
  - `intake.transition-statement` (`TransitionStatement`)
  - `intake.resume-waiting-files` (internal payload `{templateId}`, not in `IntakeJobs`; enqueued by activation, 8.10)
- **Enqueued at publish:**
  - `settlement.process-statement`
  - `banking.process-statement`
  - `disputes.process-response`
  - `ledger.golive-file-published`

  All four take `StatementPublished`, with dedupe key `{jobType}:{statementId}`.
- **SSE:** topic `ingestion`, event `file` (8.14).
- **Documents:** one UPLOAD document per stored file. The seed's samples are SAMPLE documents owned by the seed lane.
- **No business events.** Intake posts nothing; its consumers do.

### 9.4 Consumers and the line contract
The line shapes follow the consumers' written requests:

| Consumer | Reads | Contract |
|---|---|---|
| settlement (6.1-6.2, 12) | `v_statement`, `v_statement_line` | `line_type` PARCEL / ADJUSTMENT. PARCEL `payload`: `orderNumber, eventDate, status, returnReason, weightGrams, zone, codMinor, fees {FeeType: net}, vatMinor, netMinor`; `awb`, `awb_normalized`, `carrier_code` columns; `amount_minor` = `netMinor`. ADJUSTMENT: `adjustmentKind` (CLAIM_RECOVERY, PROVIDER_AP_OFFSET, OTHER), the `reference` column (`adjustmentReference`), `openItemKey`, signed `amount_minor`. No supersede at publish for REMITTANCE. |
| banking (6.1, 6.4, 20) | `v_statement` incl. `account_ref`, `opening/closing_balance_minor`, `statement_key`; `v_statement_line` CREDIT/DEBIT | BankLine; transitions of 4.2; no backward moves |
| disputes (9.6) | `v_statement_line` of COURIER_RESPONSE | `awb_normalized`, `reference` = ticket, `amount_minor` = accepted, `txn_date` = response date, `payload.decision` (always present, derived when the file has no column), `reasonCode`, `claimNumber`, `claimedMinor` |
| ledger (11.1) | `v_statement` OPENING_TB / OPENING_ITEMS, latest revision per key, not SUPERSEDED | OPENING_TB `line_type = TB`, `payload.accountCode, accountName`, `amount_minor` = debit - credit. OPENING_ITEMS `line_type` = item type; `payload.accountCode, providerCode, orderNumber, periodStart, periodEnd, moneyAccountCode, bankName, openItemKey`; `awb`, `reference` = statement ref (money account or order number when there is none), `txn_date`, `amount_minor`. |

## 10. Problem codes

All errors are `application/problem+json` with `code`. Generic ones come from the platform.

| Status | Code | Where |
|---|---|---|
| 400 | `idempotency_key_required` | upload without the header (platform) |
| 400 | `empty_file` | upload of 0 bytes |
| 400 | `validation_failed` | bean validation; a missing `file` part; mapping with both template ids; a SUSPENDED activation without `reason` |
| 400 | `malformed_request` | unreadable JSON or a structurally invalid DSL |
| 400 | `invalid_if_match` | an If-Match that names no version (platform `Problems.ifMatchVersion`) |
| 400 | `invalid_cursor` | statement lines, diff |
| 403 | `forbidden` | missing permission |
| 404 | `import_file_not_found`, `template_not_found`, `statement_not_found`, `sheet_not_found` | not visible in the caller's tenant and entity scope; grid sheet |
| 409 | `file_busy`, `file_unreadable` | mapping, grid |
| 409 | `template_not_draft`, `invalid_transition`, `template_not_verified`, `preview_stale`, `fingerprint_in_use`, `template_activation_conflict` | mapping, activate |
| 409 | `spot_check_not_applicable`, `spot_check_stale`, `revision_stale` | spot check, approval decisions |
| 409 | `maker_cannot_decide` | the template author (the SPOT_CHECK maker) or the uploader (the STATEMENT_REVISION maker) deciding (platform, approval decisions) |
| 409 | `idempotency_request_in_progress` | the same upload still running (platform) |
| 409 | `no_previous_revision`, `not_a_revision` | diff |
| 412 | `stale_version` | activate |
| 413 | `payload_too_large` | upload over 25 MB (multipart limit) |
| 422 | `idempotency_key_reused` | upload (platform) |
| 422 | `kind_not_supported`, `counterparty_unknown` | upload hints, mapping, activate |
| 422 | `invalid_template` (`errors[{path, message}]`) | mapping |
| 428 | `if_match_required` | activate without If-Match (platform convention) |
| 501 | `not_implemented` | every endpoint until the build phase |

## 11. Audit actions

Each action is recorded with `AuditLog.record(actor, action, entityType, entityId, summary, data)`. Entity types are
`intake.import_file`, `intake.statement` and `intake.import_template`.

| Action | Data |
|---|---|
| `import_file.uploaded` | `{fileName, sizeBytes, sha256, kind, counterpartyPartyId}` |
| `import_file.scanned` | `{format, fingerprint}` |
| `import_file.template_found` | `{templateId, templateVersion, activatedBy}` (`activatedBy` only when an activation resumed the file) |
| `import_file.needs_mapping` | `{fingerprint, baselineDraftId}` |
| `import_file.parsed` | `{rowCount, errorCount}` |
| `import_file.verified` / `import_file.unverified` | `{oracleMethod, statementId}` |
| `import_file.rejected` | `{reason, detail}` |
| `import_file.published` | `{statementId}` |
| `import_file.spot_check_opened` / `import_file.spot_check_approved` | `{approvalRequestId, rows}` |
| `statement.pending` / `statement.published` / `statement.rejected` | `{revision, statementKey, lineCount, computedNetMinor}` |
| `statement.state_changed` | `{from, to, actorKind, reason}` |
| `statement.transition_ignored` | `{from, to, current}` |
| `template.installed`, `template.drafted`, `template.updated` | `{familyId, templateVersion, source, fingerprint}` |
| `template.previewed` | `{importFileId, outcome, oracleMethod, linesHash}` |
| `template.activated` | `{reason}` |
| `template.retired` | `{byTemplateId}` |
| `template.suspended` | `{fileId, reason}` |
| `template.spot_check_passed` | `{approvalRequestId}` |

## 12. Edge cases

1. **Same bytes twice in the entity:** 200 with `duplicateOf`; nothing new. **The same bytes after a REJECTED file:**
   a new file, processed again. **The same bytes in another entity:** a separate file (dedupe is per entity).
2. **A re-saved XLSX:** different bytes, same lines, so `lines_hash` is equal: REJECTED with SAME_CONTENT, and the
   page links the statement.
3. **A re-issue while a revision is PENDING:** REJECTED with REVISION_PENDING. The user waits for the approval.
4. **A re-issue of a BANKED or CLOSED statement:** PENDING, then STATEMENT_REVISION. **Of a POSTED or DOES_NOT_FOOT
   statement:** published at once. Settlement supersedes the held or posted lines.
5. **A predecessor that becomes BANKED while its revision waits for a spot check:** the revision approval is added
   after the spot check (8.12).
6. **A transition delivered before the one it follows:** retried. **One delivered after the statement was
   superseded:** ignored and audited.
7. **XLSX quirks:**
   - a 1904 workbook: dates shift correctly
   - hidden sheets: readable by name
   - a formula without a cached value: blank (a row error when required)
   - merged data cells: top-left only
   - shared strings and rich text: plain text
8. **Arabic quirks:** Arabic-Indic digits, the Arabic decimal separator `٫` and grouping `٬`, bidi marks (stripped),
   tatweel and harakat (`normalizeForMatch`), parentheses negatives (Nile V2), dd/mm/yyyy text dates.
9. **CSV quirks:** BOM, Windows-1256, CRLF, quoted newlines, a trailing empty line (SKIP_BLANK), a `TOTAL` footer
   (STOP_AT_LABEL).
10. **Cells that start with `=`, `+`, `-` or `@`:** data, never evaluated. The grid returns them as text, and any CSV
    export escapes them.
11. **Unsafe files:** a zip bomb, a DOCTYPE or a macro gives UNSAFE_CONTENT. Over 25 MB gives 413 before anything is
    stored.
12. **Drift:** the template is SUSPENDED and the file REJECTED. Files already waiting in NEEDS_MAPPING are unaffected.
    The next file of the layout goes to the mapper.
13. **Two drafts of one family activated at once:** one wins. The other gets 409 `template_activation_conflict` or
    412.
14. **The same AWB twice in one statement:** keys `AWB:X` and `AWB:X#2`. Settlement flags the duplicate charge.
15. **An AWB like `-` that normalizes to nothing:** stored null. A PARCEL without AWB and order number is a row error.
16. **Nile V2 order numbers without `SB`:** kept as printed. Settlement matches on digits (settlement 6.3).
17. **A line currency different from the statement's:** the row error `currency_mismatch` (multi-currency statements
    are R2).
18. **Go-live file uploaded before the entity has `opening_period_end`:** the row error `entity_opening_date_missing`,
    so PARSE_ERRORS.
19. **Clock:** business dates come from the file or `AppClock.today()`, never from the database clock. Sandbox clocks
    work.
20. **Sandbox clone:** templates, files, statements and lines are copied with remapped ids. Documents are remapped by
    the platform's step. A SANDBOX tenant's uploads never touch the SEED.

## 13. Test plan

### 13.1 Unit tests (Surefire)
Written in the contracts phase (47 tests, green):
- `CanonicalLineJsonTest`:
  - the payload is `kind` plus the components
  - all five records round-trip
  - derived values
  - zero fees are dropped (equivalence)
  - PARCEL and ADJUSTMENT rules
  - the derived response decision
  - a payload without `kind` is refused
- `IntakeContractTypesTest`:
  - R1 kinds and consumer jobs
  - line types per kind (empty exactly when not supported in R1); go-live item type = line type
  - the counterparty rule
  - `StatementPublished` validation
  - only ROW_IDENTITY needs a spot check
- `IntakeStateMachinesTest`:
  - exact transition tables and reachability for files, statements and templates
  - tour replays:
    - Swift October through the footer to CLOSED
    - Nile V2: NEEDS_MAPPING, then mapping and activation, with V1 retired
    - rev2 superseding the POSTED rev1, then BANKED by step 8
    - a revision of a BANKED statement waiting for approval
    - spot check and DOES_NOT_FOOT
    - drift suspension
    - bank, response and go-live
  - `TransitionStatement` validation
- `TemplateDslTest`:
  - every manifest decodes strictly, passes the kind rules and round-trips
  - the counterparty rule and the sample names
  - only Nile V2 is not installed
  - defaults are filled, and the stored form omits null and empty members (D28)
  - malformed DSLs throw
  - problem paths of the kind rules
- `BaselineLexiconTest`: section 7.
- `IntakeWebContractTest`:
  - every endpoint has its `@PreAuthorize` permission and an `@Operation` summary
  - every `IntakePermissions` value is a `Permission` of module `intake` with the right approval flag
  - the module has exactly these six

To write in the build phase:
- `TemplateDslSchemaTest`: every manifest and every `TemplateDslTest` fixture validates against 6.8. Every invalid
  fixture fails the schema or the records.
- `NumberReaderTest`, `DateReaderTest`:
  - digit sets, the Arabic separators, sign conventions, `too_many_decimals`
  - DMY/MDY ambiguity, 1900/1904 serials
- `LayoutFingerprintTest` over every generator file:
  - file = its manifest's sample fingerprint
  - rev1 = rev2
  - Nile V1 ≠ V2
  - stable across runs
- `LineKeyAndHashTest`:
  - keys per type, `#n` repeats
  - canonical JSON ordering
  - `lines_hash` equal for the seed Swift template and a hand-built equivalent with an extra all-zero column
- `OracleTest`, using the generator's statements:
  - Swift October passes SUMMARY_TOTALS
  - a tampered footer falls to ROW_IDENTITY (UNVERIFIED, then DOES_NOT_FOOT at settlement)
  - a tampered row plus footer gives ORACLE_FAILED
  - tier 2 with a matching PCB credit, and with two candidates (the tier does not apply)
- `BaselineTest`:
  - the Swift CSV baseline gives the same `lines_hash` as the seed template
  - Nile V2 stops at the two-row header
  - claim-response and go-live layouts are classified by kind
- `Mt940ParserTest` (DTB sample): balances, `:61:`/`:86:` pairs.
- `HardeningTest`: zip bomb, DOCTYPE, `vbaProject.bin`, legacy XLS, PDF, oversize caps.

### 13.2 Integration tests (Failsafe, `@PlatformDataTest`)
Written in the contracts phase (green):
- `IntakeContractIT` (sections 3 and 3.7):
  - Flyway reaches version 40
  - view columns exactly; `*_minor` columns are bigint
  - RLS enabled and forced, tenant and entity policies, `security_invoker` views
  - privileges: no update or delete of lines, no delete anywhere
  - every closed value list equals its Java enum
  - the clone steps are registered after the platform's
  - a SEED clone with remapped ids; sandbox delete
- `IntakeWebContractIT` (9.2): all 11 endpoints give 403 without the permission and 501 with it. A malformed DSL gives
  400. The OpenAPI document has the multipart body, `Idempotency-Key` and `If-Match` as required headers, the tag,
  and the `TemplateDsl` and `StatementLineView` schemas.

To write in the build phase:
- **`IntakePipelineIT`**: every generator file through `process-file` with the expected state, oracle method, line
  count, computed net and keys:
  - Swift October: 172 lines, net 7,580,097, SUMMARY_TOTALS, key `SWIFT:SWF-2026-10`
  - rev2: 173 lines, 7,619,105, revision 2
  - Nile V1 files
  - ShipHub (carrier codes)
  - PCB (balances, Arabic narrations)
  - DTB MT940
  - the claim response (2 ACCEPTED, 1 REJECTED `RTS-CONFIRMED`)
  - the four go-live CSVs (GOLIVE_TIE_OUT)
- **`DedupeAndRevisionIT`**:
  - a duplicate upload gives 200 `duplicateOf`
  - a re-upload after REJECTED
  - SAME_CONTENT, REVISION_PENDING
  - the rev2 diff: +1 / ~3 / =169, net delta 39,008
  - the STATEMENT_REVISION path for a BANKED predecessor, approve and reject
- **`MappingAndActivationIT`**, tour step 6:
  - Nile V2: NEEDS_MAPPING, the baseline stops, the grid
  - the mapping with the reference DSL gives a VERIFIED preview
  - activation: 428 without If-Match, 412 stale, 409 `preview_stale` after an edit
  - V1 RETIRED, the waiting file resumed to PUBLISHED
  - `fingerprint_in_use`
- **`SpotCheckIT`**:
  - an UNVERIFIED file
  - 5 deterministic rows
  - the author deciding gives 409 `maker_cannot_decide`
  - approve publishes; reject gives REJECTED and a SUSPENDED template
  - mapper case B unlocks activation
- **`TransitionJobIT`**:
  - every allowed move audited
  - out-of-order pairs retried
  - SUPERSEDED ignored
  - an impossible move is refused by the record
- **`DriftIT`**: an ACTIVE template plus a file with changed data gives REJECTED, the template SUSPENDED, and the next
  file NEEDS_MAPPING.
- **`IngestionSseIT`**: the progress events in order for the PCB upload. Without `intake:read` there are no events.
- **`IntakeRlsIT`**: entity B cannot see entity A's files, statements or lines through the views or the endpoints.
- **`IntakeTourIT`**, with the seed lane: steps 5, 6, 7, 8 (upload and SSE) and 11 through REST, asserting the 4.x
  transitions in order. It replays the state-machine tables against real rows.

### 13.3 Commands (lane copy)
```
cd .lanes/intake/backend
JAVA_HOME="C:/Program Files/Java/jdk-25.0.4.1" ./mvnw -B verify -Dtest='app.mizan.intake.**' \
  -Dit.test='app.mizan.intake.**' -Dsurefire.failIfNoSpecifiedTests=false -Dfailsafe.failIfNoSpecifiedTests=false \
  > target/it.log 2>&1
```

## 14. Decisions

- **D1** Statements are entity-owned and templates tenant-wide. A layout belongs to a counterparty, and parties are
  tenant-wide.
- **D2** One statement row per revision, linked by `supersedes_statement_id`. The business key includes `revision` in
  its unique index, and a second index allows one successor per statement.
- **D3** PENDING and REJECTED are intake's own states, and the views hide them. A PENDING statement already has its
  lines, so the spot check can show the parsed rows. The lines are append-only and stay invisible if it is rejected.
- **D4** `statement_line` is append-only for the application. Corrections are new revisions, never updates.
- **D5** jsonb columns never hold ids, so clones copy them verbatim. The tier-2 bank line is the column
  `oracle_bank_line_id` (no FK: clone order). The preview lives on the template (`preview_report`), not on the file.
- **D6** The fingerprint is computed from files only (6.9), never from the DSL. A template stores the fingerprint of
  its sample or preview file. The function is versioned (`layout/1`).
- **D7** Uploads are idempotent (`Idempotency-Key`) and deduped by SHA-256 per entity. REJECTED files do not block a
  re-upload. Files have no If-Match endpoint, because the pipeline owns their state.
- **D8** The mapping endpoint takes no If-Match. A DRAFT update is last-write-wins and bumps `version`, so a later
  activation with an old ETag gets 412. Activation takes If-Match.
- **D9** Template equivalence is `lines_hash` over canonical JSON without `lineNo`. Zero fees are dropped, so an
  optional all-zero column does not change it.
- **D10** Any row error rejects the file. There are no partial statements, because a statement is all of its lines.
  The mapper shows the errors, and row filters handle the noise.
- **D11** Exact oracle with no tolerance. Tier 2 needs exactly one candidate credit within 10 business days. Tier 3
  needs 99.5% of the rows and a 5-row spot check by someone other than the template author.
- **D12** No backward statement transitions in R1. A reversal leaves BANKED (banking 6.4 agrees). CLOSED is allowed
  but not requested in R1.
- **D13** For REMITTANCE, settlement supersedes the predecessor after applying the difference, so it can read BANKED
  first. For the other kinds, intake supersedes at publish, because their consumers do not track revisions.
- **D14** The transition job is order-tolerant (8.11): an equal state is a no-op, an earlier one retries, and a later
  or final one is ignored and audited.
- **D15** The REMITTANCE line shape and `line_type` values follow settlement 6.2: PARCEL / ADJUSTMENT, a separate
  `returnReason`, a `fees` map by `FeeType`, `adjustmentKind`, `openItemKey`. A template's STATUS map may still name
  `RETURNED_REFUSED` / `RETURNED_UNREACHABLE` for layouts that print one combined status. `FeeType` and `AdjustmentKind`
  have the same constants as `settlement.FeeType` and `RemittanceVerified.AdjustmentKind`: intake cannot depend on
  settlement, so settlement maps them by name.
- **D16** OPENING_ITEMS `line_type` is the item type, and OPENING_TB's is `TB`, as ledger 11.1 asks. `OpenItemType`
  has no OTHER: every item must be one the ledger can key.
- **D17** COURIER_RESPONSE always carries a decision, derived from the amounts when the file has none (disputes 9.6).
  `claimNumber` is optional.
- **D18** The baseline is deterministic and lexicon-based. It handles one header row only, never activates itself,
  and creates a DRAFT with source BASELINE. Two-row and merged layouts go to the mapper, as the tour requires.
- **D19** FILE_NAME MONTH_START/MONTH_END read the first `yyyy-MM` token of the stem, so `...-2026-10-rev2.csv` still
  gives October.
- **D20** Swift STATUS RETURNED combines with RETURN_REASON into `returnReason` REFUSED or UNREACHABLE.
- **D21** Nile V2 order numbers lack the `SB` prefix and are kept as printed. Settlement matches digits (SPEC 5.5:
  "order number incl. Arabic-Indic digits").
- **D22** XLSX is read with the POI event API in one SAX pass per sheet that buffers the sheet's cells (capped at the
  row and column limits), then applies the merged regions that come after the rows. Numbers are kept as exact
  decimals, and formulas are never evaluated. (Build: one pass replaced the planned two passes.)
- **D23** Lines are written with a JDBC batch insert (1,000 rows per batch) as `mizan_app`, so RLS `WITH CHECK`
  applies. (Build: replaced the planned COPY staging; 173 lines insert in milliseconds, and no TEMPORARY privilege
  is needed.)
- **D24** `process-file` runs one step per job run (scan, lookup, then parse through publish). The state is committed
  per step, and the SSE progress reflects reality.
- **D25** The upload hints are validated synchronously over HTTP (422). The Java path relies on the pipeline's reject
  reasons.
- **D26** Approvals are opened with `openForReview`, never auto-approved. SPOT_CHECK: the subject is the import file
  (case A) or the template version (case B), there is no amount, and the maker is the template author, so the
  platform's maker-checker rule is the segregation of duties. STATEMENT_REVISION: the subject is the PENDING revision,
  the amount is |net delta|, and the maker is the uploader. The platform seeds both policies with the intake
  permissions (V5, ids `...0006-...04/05`).
- **D27** Activation resumes waiting files through the internal job `intake.resume-waiting-files`, which runs as
  SYSTEM with every entity bound. A request only sees the activator's entity scope, and a layout is tenant-wide.
- **D28** The stored DSL (`TemplateDslCodec.write`) omits null and empty members, so the stored form is exactly the
  form the JSON Schema (6.8) validates.
- **D29** Problem codes follow the platform: 428 `if_match_required` and 412 `stale_version` (`Problems.ifMatchVersion`,
  `Problems.staleVersion`), 413 `payload_too_large` from the multipart limit, and 409 `maker_cannot_decide`. 404 codes
  name the resource (`import_file_not_found`), as the other lanes do.
- **D30** (build) The layout fingerprint (`layout/1`) takes the data sheet (the first visible sheet with a header
  row), its first row with at least two text cells as the header, and a second header row only when the first has
  merged or blank cells over text below. MT940 fingerprints as `layout/1\nMT940\n{bic}`.
- **D31** (build) An MT940 statement's `period_start` is the opening balance date + 1, and `period_end` the closing
  balance date (the opening balance closes the previous day).
- **D32** (build) A numeric XLSX cell is rounded to the template scale when it differs from it by less than 1e-9
  (binary float noise); any larger fraction is `too_many_decimals`.
- **D33** (build) The SSE event on topic `ingestion` is named `ingestion.file` (`IngestionProgress.EVENT_NAME`), the
  platform convention `{topic}.{name}`; 8.14 says `file`.
- **D34** (build) The baseline uses `FILE_NAME` STEM for `STATEMENT_REF` when no statement column or label is known,
  and reads footer totals as `LABELED_VALUE` on the footer label in column A. Value maps are drafted only for the
  vocabulary fields (status, return reason, adjustment kind, line type, decision, item type); an unknown value stops
  the baseline.
- **D35** (build) Installed (seed) templates store no preview (there is no import file); their author and activator
  are the system user, source SEED, and `InstalledTemplate.oracleMethod` is the method of the install evaluation.
  Installing is idempotent per fingerprint.
- **D36** (build) The file detail's `spotCheck` is the pending request only; a decided one is visible through the
  audit and the approvals inbox.
- **D37** (build) Two concurrent uploads of the same bytes under different idempotency keys race on the unique live-sha
  index; the loser's request fails and its retry answers 200 `duplicateOf`. No savepoint is used.
- **D38** (build) A transition that arrives before its `from` state is reachable is retried by the job queue (the
  handler throws); one whose `from` can no longer be reached is ignored with the audit `statement.transition_ignored`.
- **D39** (build) BANKED -> POSTED is a consumer transition (banking unmatch, 4.2), so `StatementState.next(BANKED)`
  includes POSTED.

### 14.1 Seed hooks

Seed templates are installed through the public `IntakeSeedApi` (decision: not a migration, so the DSL stays in
`intake/templates/*.json` and is evaluated against real bytes before it goes ACTIVE):

- `IntakeSeedApi.manifests()`: the 11 shipped manifests (R1), with `seedInstalls` and `sampleFile`.
- `IntakeSeedApi.installSeedTemplates(Function<String, byte[]> sampleBytes)`: installs every manifest with
  `seedInstalls = true` (10; Nile V2 stays out for tour step 6) through `IntakeApi.installActiveTemplate`, resolving
  `counterpartyCode` with `Parties.findByCode`. Run as SYSTEM with the entity bound (`EntityScope`). Idempotent.
- `IntakeSeedApi.seedSampleFiles()`: the sample file names the seed must provide (the generator's `WorldFiles`).
- Pre-tour statements are uploaded with `IntakeApi.upload` and processed by `intake.process-file` like any upload.

## 15. Needs from the integrator and other lanes

- **Integrator:**
  - `application.yaml`: `spring.servlet.multipart.max-file-size: 25MB`, `max-request-size: 26MB`.
  - Regenerate the web OpenAPI types (`/api/openapi`): 11 intake operations and the DSL schemas.
  - Run `SqlContractTest`, `NonSuperuserMigrationIT`, `RowLevelSecurityIT` and `TenantCloneIT` on `backend/` with V40.
    The lane copy ran an older platform: RLS, clone and OpenAPI passed there, and the platform APIs intake uses
    changed only by additions since.
- **Platform (P2):**
  - disputes.md says 400 for a missing If-Match; platform.md 11 and `Problems.ifMatchVersion` say 428, which intake
    follows
  - Already delivered and used as is: `@Idempotent`, `Problems.ifMatchVersion`/`staleVersion`, `ApprovalService`
    (`openForReview`), `DocumentService`, and the SPOT_CHECK and STATEMENT_REVISION policies (V5).
- **Settlement:** the line shape of 9.4 is what 6.2 asks for; use `RemittanceLine` through `treeToValue`. Request the
  predecessor's SUPERSEDED as planned (12 d).
- **Banking:** `account_ref` is on `v_statement`. Transitions per 4.2. Reversals do not move BANKED back (D12).
- **Disputes:** `payload.decision` is always present. `claimNumber` is optional. Optionally request COURIER_RESPONSE
  PUBLISHED -> POSTED after process-response.
- **Ledger:** go-live payloads per 9.4 (`line_type` TB and the item types, `periodStart`/`periodEnd`,
  `openItemKey`). Optionally request PUBLISHED -> POSTED when the opening journal posts.
- **Seed:**
  - install the 10 manifests with `seedInstalls = true` via `IntakeApi.installActiveTemplate`, with the generator's
    sample bytes
  - upload the pre-tour statements through `IntakeApi.upload`
  - keep Nile V2 uninstalled (tour step 6)
- **Web (lane D):**
  - the import center: list, upload with SSE progress, file page with the oracle badge, errors and spot check
  - the mapper: grid, bindings, preview, activate with If-Match
  - the statement page with lines and diff (`features/intake`)
- **Build phase:** done. `internal/UnimplementedIntakeApi` is deleted and every controller answers (D30-D39 record
  the build deviations).
