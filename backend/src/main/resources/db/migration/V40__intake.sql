-- Statement intake (SPEC 5.4, docs/spec/intake.md): the schema intake with import_template, import_file, statement and
-- statement_line, the SQL contract views v_import_file, v_statement and v_statement_line (SPEC 4.4) and the sandbox
-- clone steps 4000-4030.
--
-- Rules followed here (docs/spec/lanes.md, SPEC 1.2, 2.3, 2.4):
--   * every table: tenant_id -> tenant on delete cascade, forced RLS with the tenant policy (platform_enable_rls);
--     entity-owned tables also entity_id -> legal_entity and the restrictive entity policy (platform_enable_entity_rls);
--   * every view security_invoker; other modules read intake only through the v_* views;
--   * no now()/current_date in business SQL: timestamps are bound by the application from AppClock.instant(), business
--     dates from AppClock.today(); amounts are bigint minor units next to an ISO 4217 currency;
--   * import_template is tenant-wide (a layout belongs to a counterparty, parties are tenant-wide); everything that
--     carries amounts (files, statements, lines) is entity-owned;
--   * statement_line is append-only for the application (no UPDATE, no DELETE); no table grants DELETE.

-- 1. Schema and privileges ------------------------------------------------------------------------------------------
create schema if not exists intake;
comment on schema intake is 'Statement intake: uploaded files, templates, verified statements and their canonical lines.';

grant usage on schema intake to mizan_app;
-- Later intake migrations: new relations are readable by the application; writes are granted per table, explicitly.
alter default privileges in schema intake grant select on tables to mizan_app;
alter default privileges in schema intake grant usage, select on sequences to mizan_app;

-- 2. import_template ---------------------------------------------------------------------------------------------------
-- One row per template version. Versions of one template share family_id (the id of version 1); editing an ACTIVE
-- template creates the next version as a DRAFT, and activating it retires the previous ACTIVE version.
create table intake.import_template (
    id                     uuid        primary key,
    tenant_id              uuid        not null references tenant (id) on delete cascade,
    family_id              uuid        not null,
    template_version       int         not null check (template_version >= 1),
    name                   text        not null check (btrim(name) <> '' and length(name) <= 120),
    kind                   text        not null
        check (kind in ('REMITTANCE', 'WALLET', 'PAYOUT', 'MARKETPLACE', 'BANK', 'CARD', 'CASH_COUNT',
                        'COURIER_RESPONSE', 'OPENING_TB', 'OPENING_ITEMS', 'PAYROLL', 'STOCK_SNAPSHOT', 'AD_SPEND',
                        'ISSUED_DOCUMENTS', 'BALANCE_REPORT')),
    counterparty_party_id  uuid        null references party (id),
    format                 text        not null check (format in ('CSV', 'XLSX', 'MT940')),
    fingerprint            text        not null check (fingerprint ~ '^[0-9a-f]{64}$'),
    dsl                    jsonb       not null check (jsonb_typeof(dsl) = 'object'),
    state                  text        not null check (state in ('DRAFT', 'ACTIVE', 'SUSPENDED', 'RETIRED')),
    source                 text        not null check (source in ('SEED', 'MAPPER', 'BASELINE', 'AI_DRAFT')),
    author_id              uuid        not null references app_user (id),
    activated_by           uuid        null references app_user (id),
    activated_at           timestamptz null,
    suspended_at           timestamptz null,
    suspended_reason       text        null,
    suspended_by_file_id   uuid        null,
    retired_at             timestamptz null,
    preview_import_file_id uuid        null,
    preview_outcome        text        null check (preview_outcome in ('VERIFIED', 'UNVERIFIED', 'REJECTED')),
    preview_oracle_method  text        null
        check (preview_oracle_method in ('SUMMARY_TOTALS', 'BANK_CREDIT_AND_COUNT', 'ROW_IDENTITY', 'GOLIVE_TIE_OUT')),
    previewed_at           timestamptz null,
    preview_report         jsonb       null check (jsonb_typeof(preview_report) = 'object'),
    spot_check_request_id  uuid        null,
    spot_check_passed_at   timestamptz null,
    version                int         not null default 0,
    created_at             timestamptz not null,
    updated_at             timestamptz not null,
    constraint import_template_family_version_key unique (tenant_id, family_id, template_version),
    constraint import_template_activation_check check (state = 'DRAFT' or activated_at is not null),
    constraint import_template_suspension_check check (state <> 'SUSPENDED' or suspended_at is not null),
    constraint import_template_retirement_check check (state <> 'RETIRED' or retired_at is not null),
    constraint import_template_preview_check check (
        (preview_outcome is null) = (previewed_at is null) and (preview_outcome is null) = (preview_report is null)
        and (preview_outcome is null) = (preview_import_file_id is null))
);
-- At most one ACTIVE version per template, and one ACTIVE template per layout: the lookup by fingerprint is exact.
create unique index import_template_one_active_version_idx on intake.import_template (tenant_id, family_id)
    where state = 'ACTIVE';
create unique index import_template_active_fingerprint_idx on intake.import_template (tenant_id, fingerprint)
    where state = 'ACTIVE';
create index import_template_fingerprint_idx on intake.import_template (tenant_id, fingerprint, state);
create index import_template_list_idx on intake.import_template (tenant_id, kind, state, name);
select platform_enable_rls('intake.import_template');

comment on table intake.import_template is
    'Statement templates (closed DSL, docs/spec/intake.md section 6), one row per version. Tenant-wide.';
comment on column intake.import_template.id is 'The version id; intake.v_import_file.template_id points here.';
comment on column intake.import_template.family_id is 'Shared by every version of one template (the id of version 1).';
comment on column intake.import_template.template_version is 'Template version, 1, 2, ... within the family.';
comment on column intake.import_template.name is 'Display name, e.g. "Swift CSV".';
comment on column intake.import_template.kind is 'Statement kind the template produces (StatementKind).';
comment on column intake.import_template.counterparty_party_id is
    'The provider or bank whose files use this layout; null for layouts that name the counterparty per file or per line.';
comment on column intake.import_template.format is 'CSV, XLSX or MT940 (MT940 is the built-in parser).';
comment on column intake.import_template.fingerprint is
    'Layout fingerprint (hex SHA-256 of normalized header cells, sheet names and column count; MT940: format and BIC).';
comment on column intake.import_template.dsl is 'The template DSL document (TemplateDsl, dslVersion 1).';
comment on column intake.import_template.state is 'DRAFT -> ACTIVE -> SUSPENDED -> ACTIVE | RETIRED (TemplateState).';
comment on column intake.import_template.source is
    'Where the version came from: SEED (seed builder), MAPPER (manual mapper), BASELINE (header synonyms), AI_DRAFT (R3).';
comment on column intake.import_template.author_id is
    'Template author: the maker of its SPOT_CHECK approvals, so the author can never sign the spot check (MZ004).';
comment on column intake.import_template.activated_by is 'Who activated the version (templates:activate).';
comment on column intake.import_template.activated_at is 'When the version was (last) activated.';
comment on column intake.import_template.suspended_at is 'When drift suspended the version (a later file failed the oracle).';
comment on column intake.import_template.suspended_reason is 'Why the version was suspended (oracle report summary).';
comment on column intake.import_template.suspended_by_file_id is 'The import file whose oracle failure suspended it.';
comment on column intake.import_template.retired_at is 'When the version was retired (a newer version was activated).';
comment on column intake.import_template.preview_import_file_id is
    'The file the last mapper preview parsed (intake.import_file id; no foreign key, files are entity-owned).';
comment on column intake.import_template.preview_outcome is
    'Oracle outcome of the last preview: VERIFIED, UNVERIFIED or REJECTED. Activation needs VERIFIED, or UNVERIFIED with a passed spot check.';
comment on column intake.import_template.preview_oracle_method is 'Oracle tier that produced the last preview outcome.';
comment on column intake.import_template.previewed_at is 'When the last preview ran.';
comment on column intake.import_template.preview_report is
    'The last preview (header values, totals, oracle report, first errors and lines; TemplatePreviewView without ids).';
comment on column intake.import_template.spot_check_request_id is
    'SPOT_CHECK approval request opened for this version (approval_request id), if any.';
comment on column intake.import_template.spot_check_passed_at is
    'When a SPOT_CHECK for this version was approved by someone other than the author.';
comment on column intake.import_template.version is 'Optimistic concurrency version (ETag / If-Match).';
comment on column intake.import_template.created_at is 'Real time of creation (AppClock.instant()).';
comment on column intake.import_template.updated_at is 'Real time of the last change (AppClock.instant()).';

-- 3. import_file -------------------------------------------------------------------------------------------------------
create table intake.import_file (
    id                    uuid        primary key,
    tenant_id             uuid        not null references tenant (id) on delete cascade,
    entity_id             uuid        not null references legal_entity (id),
    file_name             text        not null check (btrim(file_name) <> '' and length(file_name) <= 255),
    content_type          text        not null,
    size_bytes            bigint      not null check (size_bytes between 1 and 26214400),
    sha256                bytea       not null check (octet_length(sha256) = 32),
    document_id           uuid        not null references document (id),
    format                text        null check (format in ('CSV', 'XLSX', 'MT940')),
    kind                  text        null
        check (kind in ('REMITTANCE', 'WALLET', 'PAYOUT', 'MARKETPLACE', 'BANK', 'CARD', 'CASH_COUNT',
                        'COURIER_RESPONSE', 'OPENING_TB', 'OPENING_ITEMS', 'PAYROLL', 'STOCK_SNAPSHOT', 'AD_SPEND',
                        'ISSUED_DOCUMENTS', 'BALANCE_REPORT')),
    counterparty_party_id uuid        null references party (id),
    fingerprint           text        null check (fingerprint ~ '^[0-9a-f]{64}$'),
    state                 text        not null
        check (state in ('UPLOADED', 'SCANNED', 'TEMPLATE_FOUND', 'NEEDS_MAPPING', 'PARSED', 'VERIFIED', 'UNVERIFIED',
                         'REJECTED', 'PUBLISHED')),
    template_id           uuid        null references intake.import_template (id),
    template_version      int         null check (template_version >= 1),
    oracle_method         text        null
        check (oracle_method in ('SUMMARY_TOTALS', 'BANK_CREDIT_AND_COUNT', 'ROW_IDENTITY', 'GOLIVE_TIE_OUT')),
    oracle_report         jsonb       null check (jsonb_typeof(oracle_report) = 'object'),
    row_count             int         null check (row_count >= 0),
    error_count           int         not null default 0 check (error_count >= 0),
    errors                jsonb       not null default '[]'::jsonb check (jsonb_typeof(errors) = 'array'),
    reject_reason         text        null
        check (reject_reason in ('UNSUPPORTED_FORMAT', 'UNSAFE_CONTENT', 'KIND_NOT_SUPPORTED', 'HINT_MISMATCH',
                                 'PARSE_ERRORS', 'NO_LINES', 'ORACLE_FAILED', 'COUNTERPARTY_UNKNOWN',
                                 'REVISION_PENDING', 'SAME_CONTENT', 'SPOT_CHECK_REJECTED', 'REVISION_REJECTED')),
    oracle_bank_line_id   uuid        null,
    spot_check_request_id uuid        null,
    uploaded_by           uuid        not null references app_user (id),
    uploaded_at           timestamptz not null,
    state_changed_at      timestamptz not null,
    version               int         not null default 0,
    constraint import_file_template_pair_check check ((template_id is null) = (template_version is null)),
    constraint import_file_template_state_check check (
        state in ('UPLOADED', 'SCANNED', 'NEEDS_MAPPING', 'REJECTED') or template_id is not null),
    constraint import_file_oracle_state_check check (
        state not in ('VERIFIED', 'UNVERIFIED', 'PUBLISHED') or oracle_method is not null),
    constraint import_file_rejected_check check ((state = 'REJECTED') = (reject_reason is not null))
);
-- SHA-256 dedupe (per entity, as RLS sees it): the same bytes return the existing file; a REJECTED file does not block
-- a re-upload, so a file can be processed again once its template is fixed.
create unique index import_file_sha256_idx on intake.import_file (tenant_id, entity_id, sha256)
    where state <> 'REJECTED';
create index import_file_list_idx on intake.import_file (tenant_id, entity_id, uploaded_at desc, id desc);
create index import_file_needs_mapping_idx on intake.import_file (tenant_id, fingerprint) where state = 'NEEDS_MAPPING';
create index import_file_template_idx on intake.import_file (template_id) where template_id is not null;
create index import_file_document_idx on intake.import_file (document_id);
select platform_enable_rls('intake.import_file');
select platform_enable_entity_rls('intake.import_file');

comment on table intake.import_file is
    'Uploaded statement files and their pipeline state (UPLOADED -> ... -> PUBLISHED). The bytes live in document.';
comment on column intake.import_file.id is 'Import file id (UUIDv7).';
comment on column intake.import_file.entity_id is 'Legal entity the file was uploaded for (X-Mizan-Entity).';
comment on column intake.import_file.file_name is 'File name as uploaded (canonicalized, path stripped).';
comment on column intake.import_file.content_type is 'Content type the client declared; the scan sniffs the real format.';
comment on column intake.import_file.size_bytes is 'Size in bytes, at most 25 MB.';
comment on column intake.import_file.sha256 is 'SHA-256 of the bytes (dedupe key; v_import_file.sha256_hex).';
comment on column intake.import_file.document_id is 'The stored bytes (document kind UPLOAD, subject intake.import_file).';
comment on column intake.import_file.format is 'Sniffed format after SCANNED: CSV, XLSX or MT940.';
comment on column intake.import_file.kind is
    'Statement kind: the upload hint until a template is found, then the template''s kind.';
comment on column intake.import_file.counterparty_party_id is
    'Counterparty: the upload hint until a template or the file names it.';
comment on column intake.import_file.fingerprint is 'Layout fingerprint computed by the scan (hex SHA-256).';
comment on column intake.import_file.state is
    'UPLOADED -> SCANNED -> TEMPLATE_FOUND | NEEDS_MAPPING -> PARSED -> VERIFIED | UNVERIFIED | REJECTED -> PUBLISHED.';
comment on column intake.import_file.template_id is 'Template version that parsed the file.';
comment on column intake.import_file.template_version is 'Version number of template_id (denormalized for the view).';
comment on column intake.import_file.oracle_method is 'Oracle tier that verified the file (OracleMethod), if any passed.';
comment on column intake.import_file.oracle_report is
    'Oracle report: declared vs computed totals, tiers tried, identity failures (docs/spec/intake.md section 5).';
comment on column intake.import_file.row_count is 'Data rows parsed into canonical lines.';
comment on column intake.import_file.error_count is 'Rows that failed to parse (all of them, not only the stored ones).';
comment on column intake.import_file.errors is 'The first 200 row errors: [{row, column, field, code, message}] (RowErrorView).';
comment on column intake.import_file.reject_reason is 'Why the file is REJECTED (closed list), null otherwise.';
comment on column intake.import_file.oracle_bank_line_id is
    'Tier 2 (BANK_CREDIT_AND_COUNT): the bank statement line whose credit equals the net (no foreign key: clone order).';
comment on column intake.import_file.spot_check_request_id is 'SPOT_CHECK approval request for this file, if one was opened.';
comment on column intake.import_file.uploaded_by is 'Uploader (app_user); the system user for seed uploads.';
comment on column intake.import_file.uploaded_at is 'Real time of the upload (AppClock.instant()).';
comment on column intake.import_file.state_changed_at is 'Real time of the last state change.';
comment on column intake.import_file.version is 'Optimistic concurrency version.';

-- 4. statement ---------------------------------------------------------------------------------------------------------
-- One row per revision. A statement exists once its file passed the oracle (VERIFIED or UNVERIFIED): it is PENDING
-- until published (spot check or revision approval outstanding) and REJECTED if that never happens. Downstream modules
-- move published statements through intake.transition-statement jobs.
create table intake.statement (
    id                           uuid        primary key,
    tenant_id                    uuid        not null references tenant (id) on delete cascade,
    entity_id                    uuid        not null references legal_entity (id),
    import_file_id               uuid        not null references intake.import_file (id),
    kind                         text        not null
        check (kind in ('REMITTANCE', 'WALLET', 'PAYOUT', 'MARKETPLACE', 'BANK', 'CARD', 'CASH_COUNT',
                        'COURIER_RESPONSE', 'OPENING_TB', 'OPENING_ITEMS', 'PAYROLL', 'STOCK_SNAPSHOT', 'AD_SPEND',
                        'ISSUED_DOCUMENTS', 'BALANCE_REPORT')),
    counterparty_party_id        uuid        null references party (id),
    statement_ref                text        not null check (btrim(statement_ref) <> '' and length(statement_ref) <= 200),
    statement_key                text        not null check (btrim(statement_key) <> ''),
    period_start                 date        not null,
    period_end                   date        not null,
    statement_date               date        not null,
    account_ref                  text        null,
    revision                     int         not null check (revision >= 1),
    supersedes_statement_id      uuid        null references intake.statement (id),
    state                        text        not null
        check (state in ('PENDING', 'PUBLISHED', 'MATCHED', 'POSTED', 'BANKED', 'CLOSED', 'DOES_NOT_FOOT',
                         'SUPERSEDED', 'REJECTED')),
    oracle_method                text        not null
        check (oracle_method in ('SUMMARY_TOTALS', 'BANK_CREDIT_AND_COUNT', 'ROW_IDENTITY', 'GOLIVE_TIE_OUT')),
    currency                     text        not null check (currency ~ '^[A-Z]{3}$'),
    opening_balance_minor        bigint      null,
    closing_balance_minor        bigint      null,
    declared_net_minor           bigint      null,
    computed_net_minor           bigint      not null,
    line_count                   int         not null check (line_count >= 0),
    declared_totals              jsonb       not null default '{}'::jsonb check (jsonb_typeof(declared_totals) = 'object'),
    computed_totals              jsonb       not null default '{}'::jsonb check (jsonb_typeof(computed_totals) = 'object'),
    lines_hash                   text        not null check (lines_hash ~ '^[0-9a-f]{64}$'),
    revision_request_id          uuid        null,
    published_at                 timestamptz null,
    state_changed_at             timestamptz not null,
    created_at                   timestamptz not null,
    version                      int         not null default 0,
    constraint statement_period_check check (period_start <= period_end),
    constraint statement_supersedes_check check ((revision = 1) = (supersedes_statement_id is null)),
    constraint statement_not_self_check check (supersedes_statement_id is null or supersedes_statement_id <> id),
    constraint statement_published_check check ((state in ('PENDING', 'REJECTED')) = (published_at is null)),
    constraint statement_counterparty_check check (
        kind in ('OPENING_TB', 'OPENING_ITEMS', 'CASH_COUNT', 'PAYROLL', 'STOCK_SNAPSHOT')
        or counterparty_party_id is not null),
    constraint statement_import_file_key unique (import_file_id)
);
-- Business key (counterparty, statement_ref, period) per entity and kind: a re-issue is the next revision. Revisions
-- count only statements that were not rejected, so a rejected pending revision frees its number.
create unique index statement_business_key_idx on intake.statement
    (tenant_id, entity_id, kind, counterparty_party_id, statement_ref, period_start, period_end, revision)
    nulls not distinct where state <> 'REJECTED';
-- A statement has at most one live successor.
create unique index statement_successor_idx on intake.statement (supersedes_statement_id)
    where supersedes_statement_id is not null and state <> 'REJECTED';
create index statement_list_idx on intake.statement (tenant_id, entity_id, statement_date desc, id desc);
create index statement_key_idx on intake.statement (tenant_id, statement_key);
create index statement_counterparty_idx on intake.statement (tenant_id, counterparty_party_id, period_end);
select platform_enable_rls('intake.statement');
select platform_enable_entity_rls('intake.statement');

comment on table intake.statement is
    'Verified statements, one row per revision. PENDING -> PUBLISHED -> MATCHED -> POSTED -> BANKED -> CLOSED; DOES_NOT_FOOT; SUPERSEDED; REJECTED.';
comment on column intake.statement.id is 'Statement id (UUIDv7).';
comment on column intake.statement.entity_id is 'Legal entity (the import file''s).';
comment on column intake.statement.import_file_id is 'The file this revision was parsed from (one statement per file).';
comment on column intake.statement.kind is 'Statement kind (StatementKind).';
comment on column intake.statement.counterparty_party_id is
    'Provider, aggregator or bank (party); null only for kinds without one (go-live files, internal reports).';
comment on column intake.statement.statement_ref is
    'The counterparty''s statement number, e.g. SWF-2026-10; derived when the layout has none (docs/spec/intake.md 6.6).';
comment on column intake.statement.statement_key is
    'Display key {providerCode}:{statementRef}, e.g. SWIFT:SWF-2026-10 ({KIND}:{statementRef} without a counterparty).';
comment on column intake.statement.period_start is 'First business date the statement covers.';
comment on column intake.statement.period_end is 'Last business date the statement covers.';
comment on column intake.statement.statement_date is 'Date printed on the statement (period_end when the layout has none).';
comment on column intake.statement.account_ref is
    'Bank account named by the file (BANK: account number or IBAN as printed, canonicalized); banking resolves the money account.';
comment on column intake.statement.revision is 'Revision of the business key: 1 for the first issue, n+1 for a re-issue.';
comment on column intake.statement.supersedes_statement_id is 'The revision this one replaces (null for revision 1).';
comment on column intake.statement.state is 'StatementState; v_statement hides PENDING and REJECTED rows.';
comment on column intake.statement.oracle_method is 'Oracle tier that verified the lines (OracleMethod).';
comment on column intake.statement.currency is 'ISO 4217 currency of every amount of the statement.';
comment on column intake.statement.opening_balance_minor is 'BANK: opening balance as printed (minor units); null otherwise.';
comment on column intake.statement.closing_balance_minor is 'BANK: closing balance as printed (minor units); null otherwise.';
comment on column intake.statement.declared_net_minor is
    'Net the counterparty declares (footer or summary), null when the layout declares none. Settlement compares it with computed_net_minor (DOES_NOT_FOOT).';
comment on column intake.statement.computed_net_minor is
    'Sum of the lines'' amount_minor (REMITTANCE: net payable; BANK: credits - debits; COURIER_RESPONSE: accepted).';
comment on column intake.statement.line_count is 'Number of statement lines.';
comment on column intake.statement.declared_totals is 'Every declared total read by the template: {DeclaredTotal: minor units or count}.';
comment on column intake.statement.computed_totals is 'The same totals computed from the lines.';
comment on column intake.statement.lines_hash is
    'SHA-256 over the sorted line hashes: two parses are equivalent when their lines_hash is equal (PRODUCT 5.1).';
comment on column intake.statement.revision_request_id is
    'STATEMENT_REVISION approval request (revision of a BANKED or CLOSED statement), if any.';
comment on column intake.statement.published_at is 'Real time of publication; null while PENDING or REJECTED.';
comment on column intake.statement.state_changed_at is 'Real time of the last state change.';
comment on column intake.statement.created_at is 'Real time of creation (AppClock.instant()).';
comment on column intake.statement.version is 'Optimistic concurrency version.';

-- 5. statement_line ----------------------------------------------------------------------------------------------------
-- Append-only: lines are written once with their statement and never change. The *_normalized columns are computed in
-- Java (awb and reference by the AWB rule of commerce.fn_normalize_awb, description by ArabicText.normalizeForMatch).
create table intake.statement_line (
    id                     uuid        primary key,
    tenant_id              uuid        not null references tenant (id) on delete cascade,
    entity_id              uuid        not null references legal_entity (id),
    statement_id           uuid        not null references intake.statement (id),
    line_no                int         not null check (line_no >= 1),
    line_type              text        not null
        check (line_type in ('PARCEL', 'ADJUSTMENT', 'CREDIT', 'DEBIT', 'RESPONSE', 'TB', 'PENDING_COD',
                             'REMITTANCE_IN_TRANSIT', 'PROVIDER_PAYABLE', 'BANK_BALANCE')),
    line_key               text        not null check (btrim(line_key) <> ''),
    line_hash              text        not null check (line_hash ~ '^[0-9a-f]{64}$'),
    source_row             int         null check (source_row >= 1),
    txn_date               date        null,
    value_date             date        null,
    reference              text        null,
    reference_normalized   text        null,
    awb                    text        null,
    awb_normalized         text        null,
    carrier_code           text        null,
    amount_minor           bigint      not null,
    currency               text        not null check (currency ~ '^[A-Z]{3}$'),
    description            text        null,
    description_normalized text        null,
    payload                jsonb       not null check (jsonb_typeof(payload) = 'object'),
    created_at             timestamptz not null,
    constraint statement_line_no_key unique (statement_id, line_no),
    constraint statement_line_key_key unique (statement_id, line_key),
    constraint statement_line_awb_check check ((awb is null) = (awb_normalized is null)),
    constraint statement_line_reference_check check ((reference is null) = (reference_normalized is null)),
    constraint statement_line_description_check check ((description is null) = (description_normalized is null))
);
create index statement_line_awb_idx on intake.statement_line (tenant_id, awb_normalized) where awb_normalized is not null;
create index statement_line_reference_idx on intake.statement_line (tenant_id, reference_normalized)
    where reference_normalized is not null;
create index statement_line_bank_credit_idx on intake.statement_line (tenant_id, entity_id, currency, amount_minor)
    where line_type = 'CREDIT';
select platform_enable_rls('intake.statement_line');
select platform_enable_entity_rls('intake.statement_line');

comment on table intake.statement_line is
    'Canonical statement lines (CanonicalLine), append-only. payload is the full canonical line; the columns project it.';
comment on column intake.statement_line.id is 'Line id (UUIDv7).';
comment on column intake.statement_line.entity_id is 'Legal entity (the statement''s).';
comment on column intake.statement_line.statement_id is 'The statement revision the line belongs to.';
comment on column intake.statement_line.line_no is 'Line number within the statement, 1.. in file order.';
comment on column intake.statement_line.line_type is
    'LineType: PARCEL | ADJUSTMENT (REMITTANCE), CREDIT | DEBIT (BANK), RESPONSE, TB, and the OPENING_ITEMS item type (PENDING_COD | REMITTANCE_IN_TRANSIT | PROVIDER_PAYABLE | BANK_BALANCE).';
comment on column intake.statement_line.line_key is
    'Identity of the line within its business key (e.g. AWB:SW40320533, with #2 for a repeat): revisions are diffed on it.';
comment on column intake.statement_line.line_hash is 'Hex SHA-256 of the canonical line without line_no and source_row.';
comment on column intake.statement_line.source_row is 'Row in the source file (CSV record, sheet row, or MT940 :61: ordinal).';
comment on column intake.statement_line.txn_date is
    'Business date of the line: REMITTANCE event date, BANK booking date, COURIER_RESPONSE response date, OPENING_ITEMS item date.';
comment on column intake.statement_line.value_date is 'BANK: value date; null otherwise.';
comment on column intake.statement_line.reference is
    'Reference as printed and canonicalized: REMITTANCE order number, BANK customer reference, TB account code.';
comment on column intake.statement_line.reference_normalized is
    'The AWB rule of commerce.fn_normalize_awb (NFKC, ASCII digits, only [0-9A-Za-z], upper case) applied to reference.';
comment on column intake.statement_line.awb is 'Air waybill as printed (canonicalized).';
comment on column intake.statement_line.awb_normalized is
    'The AWB rule of commerce.fn_normalize_awb (NFKC, ASCII digits, only [0-9A-Za-z], upper case) applied to awb.';
comment on column intake.statement_line.carrier_code is 'Aggregator lines: the carrier party code (LOTUS, CANAL); null otherwise.';
comment on column intake.statement_line.amount_minor is
    'Signed amount in minor units: REMITTANCE net payable, BANK +credit/-debit, COURIER_RESPONSE accepted, TB debit - credit, OPENING_ITEMS item amount.';
comment on column intake.statement_line.currency is 'ISO 4217 currency of amount_minor.';
comment on column intake.statement_line.description is 'Narration or description as printed (canonicalized).';
comment on column intake.statement_line.description_normalized is 'ArabicText.normalizeForMatch(description).';
comment on column intake.statement_line.payload is
    'The complete canonical line of its kind as JSON (CanonicalLine with a "kind" discriminator).';
comment on column intake.statement_line.created_at is 'Real time of creation (AppClock.instant()).';

-- 6. Privileges --------------------------------------------------------------------------------------------------------
grant select, insert, update on intake.import_template, intake.import_file, intake.statement to mizan_app;
grant select, insert on intake.statement_line to mizan_app;
revoke update, delete, truncate on intake.statement_line from mizan_app;
revoke delete, truncate on intake.import_template, intake.import_file, intake.statement from mizan_app;

-- 7. The SQL contract (SPEC 4.4) ------------------------------------------------------------------------------------------
-- Columns may be added, never renamed or dropped within a release. Only published statements (and their lines) are
-- visible: PENDING and REJECTED revisions are intake's own business.
create view intake.v_import_file with (security_invoker = true) as
select f.id,
       f.tenant_id,
       f.entity_id,
       f.file_name,
       encode(f.sha256, 'hex') as sha256_hex,
       f.kind,
       f.counterparty_party_id,
       f.state,
       f.template_id,
       f.template_version,
       f.oracle_method,
       f.row_count,
       f.uploaded_by,
       f.uploaded_at,
       f.document_id
from intake.import_file f;

create view intake.v_statement with (security_invoker = true) as
select s.id,
       s.tenant_id,
       s.entity_id,
       s.import_file_id,
       s.kind,
       s.counterparty_party_id,
       s.statement_ref,
       s.statement_key,
       s.period_start,
       s.period_end,
       s.statement_date,
       s.revision,
       s.supersedes_statement_id,
       s.state,
       s.oracle_method,
       s.currency,
       s.opening_balance_minor,
       s.closing_balance_minor,
       s.declared_net_minor,
       s.computed_net_minor,
       s.line_count,
       -- additions beyond SPEC 4.4
       s.account_ref,
       s.lines_hash,
       s.published_at
from intake.statement s
where s.state not in ('PENDING', 'REJECTED');

create view intake.v_statement_line with (security_invoker = true) as
select l.id,
       l.tenant_id,
       l.entity_id,
       l.statement_id,
       l.line_no,
       l.line_type,
       l.txn_date,
       l.value_date,
       l.reference,
       l.reference_normalized,
       l.awb,
       l.awb_normalized,
       l.carrier_code,
       l.amount_minor,
       l.currency,
       l.description,
       l.description_normalized,
       l.payload,
       -- additions beyond SPEC 4.4
       l.line_key,
       l.line_hash,
       l.source_row
from intake.statement_line l
where exists (select 1
              from intake.statement s
              where s.id = l.statement_id
                and s.state not in ('PENDING', 'REJECTED'));

grant select on intake.v_import_file, intake.v_statement, intake.v_statement_line to mizan_app;
revoke insert, update, delete on intake.v_import_file, intake.v_statement, intake.v_statement_line from mizan_app;

comment on view intake.v_import_file is 'SQL contract: import files (SPEC 4.4).';
comment on view intake.v_statement is 'SQL contract: published statements, every revision (SPEC 4.4).';
comment on view intake.v_statement_line is 'SQL contract: lines of published statements (SPEC 4.4).';

-- 8. Sandbox clone steps (ordinals 4000-4999) ---------------------------------------------------------------------------
-- Every uuid column is remapped with remap_id(), including references to platform rows (users, parties, documents, approval
-- requests) and the plain uuid columns without a foreign key; jsonb columns never hold ids, so they are copied verbatim.
-- The steps run after the platform's (document = 190).
create or replace function clone_intake_import_template(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    insert into intake.import_template (id, tenant_id, family_id, template_version, name, kind, counterparty_party_id,
                                        format, fingerprint, dsl, state, source, author_id, activated_by, activated_at,
                                        suspended_at, suspended_reason, suspended_by_file_id, retired_at,
                                        preview_import_file_id, preview_outcome, preview_oracle_method, previewed_at,
                                        preview_report,
                                        spot_check_request_id, spot_check_passed_at, version, created_at, updated_at)
    select remap_id(t.id, target), target, remap_id(t.family_id, target), t.template_version, t.name, t.kind,
           remap_id(t.counterparty_party_id, target), t.format, t.fingerprint, t.dsl, t.state, t.source,
           remap_id(t.author_id, target), remap_id(t.activated_by, target), t.activated_at, t.suspended_at,
           t.suspended_reason, remap_id(t.suspended_by_file_id, target), t.retired_at,
           remap_id(t.preview_import_file_id, target), t.preview_outcome, t.preview_oracle_method, t.previewed_at,
           t.preview_report,
           remap_id(t.spot_check_request_id, target), t.spot_check_passed_at, t.version, t.created_at, t.updated_at
    from intake.import_template t
    where t.tenant_id = seed;
end
$fn$;

create or replace function clone_intake_import_file(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    insert into intake.import_file (id, tenant_id, entity_id, file_name, content_type, size_bytes, sha256, document_id,
                                    format, kind, counterparty_party_id, fingerprint, state, template_id,
                                    template_version, oracle_method, oracle_report, row_count, error_count, errors,
                                    reject_reason, oracle_bank_line_id, spot_check_request_id, uploaded_by, uploaded_at,
                                    state_changed_at, version)
    select remap_id(f.id, target), target, remap_id(f.entity_id, target), f.file_name, f.content_type, f.size_bytes,
           f.sha256, remap_id(f.document_id, target), f.format, f.kind, remap_id(f.counterparty_party_id, target),
           f.fingerprint, f.state, remap_id(f.template_id, target), f.template_version, f.oracle_method,
           f.oracle_report, f.row_count, f.error_count, f.errors, f.reject_reason,
           remap_id(f.oracle_bank_line_id, target),
           remap_id(f.spot_check_request_id, target), remap_id(f.uploaded_by, target), f.uploaded_at,
           f.state_changed_at, f.version
    from intake.import_file f
    where f.tenant_id = seed;
end
$fn$;

-- supersedes_statement_id references the same table: one INSERT ... SELECT checks it at the end of the statement.
create or replace function clone_intake_statement(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    insert into intake.statement (id, tenant_id, entity_id, import_file_id, kind, counterparty_party_id, statement_ref,
                                  statement_key, period_start, period_end, statement_date, account_ref, revision,
                                  supersedes_statement_id, state, oracle_method, currency, opening_balance_minor,
                                  closing_balance_minor, declared_net_minor, computed_net_minor, line_count,
                                  declared_totals, computed_totals, lines_hash, revision_request_id, published_at,
                                  state_changed_at, created_at, version)
    select remap_id(s.id, target), target, remap_id(s.entity_id, target), remap_id(s.import_file_id, target), s.kind,
           remap_id(s.counterparty_party_id, target), s.statement_ref, s.statement_key, s.period_start, s.period_end,
           s.statement_date, s.account_ref, s.revision, remap_id(s.supersedes_statement_id, target), s.state,
           s.oracle_method, s.currency, s.opening_balance_minor, s.closing_balance_minor, s.declared_net_minor,
           s.computed_net_minor, s.line_count, s.declared_totals, s.computed_totals, s.lines_hash,
           remap_id(s.revision_request_id, target), s.published_at, s.state_changed_at, s.created_at, s.version
    from intake.statement s
    where s.tenant_id = seed;
end
$fn$;

create or replace function clone_intake_statement_line(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    insert into intake.statement_line (id, tenant_id, entity_id, statement_id, line_no, line_type, line_key, line_hash,
                                       source_row, txn_date, value_date, reference, reference_normalized, awb,
                                       awb_normalized, carrier_code, amount_minor, currency, description,
                                       description_normalized, payload, created_at)
    select remap_id(l.id, target), target, remap_id(l.entity_id, target), remap_id(l.statement_id, target), l.line_no,
           l.line_type, l.line_key, l.line_hash, l.source_row, l.txn_date, l.value_date, l.reference,
           l.reference_normalized, l.awb, l.awb_normalized, l.carrier_code, l.amount_minor, l.currency, l.description,
           l.description_normalized, l.payload, l.created_at
    from intake.statement_line l
    where l.tenant_id = seed;
end
$fn$;

revoke execute on function clone_intake_import_template(uuid, uuid) from public;
revoke execute on function clone_intake_import_file(uuid, uuid) from public;
revoke execute on function clone_intake_statement(uuid, uuid) from public;
revoke execute on function clone_intake_statement_line(uuid, uuid) from public;

insert into tenant_clone_step (ordinal, module, clone_fn) values
    (4000, 'intake', 'clone_intake_import_template'),
    (4010, 'intake', 'clone_intake_import_file'),
    (4020, 'intake', 'clone_intake_statement'),
    (4030, 'intake', 'clone_intake_statement_line');
