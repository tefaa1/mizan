-- =====================================================================================================================
-- V4: legal entities and the platform services modules build on
--   1. entity scope: platform_entity_scope(), platform_enable_entity_rls(regclass)
--   2. business calendars and the business-day functions every module uses for deadlines, lags and due dates
--   3. legal entities (tenant.primary_entity_id), parties
--   4. approvals: policies, requests, decisions (segregation of duties: MZ004)
--   5. idempotency keys, connectors, webhook inbox
--   6. documents and their content-addressed blobs (document_blob: no tenant, no RLS, no app privileges)
--   7. clone steps of these tables
-- Every table here except document_blob has tenant_id and FORCE RLS; entity-owned tables add the entity policy.
-- =====================================================================================================================

-- 1. Entity scope -----------------------------------------------------------------------------------------------------
-- The tenant-aware transaction manager sets, at transaction begin and in one statement, app.tenant_id, app.entity_ids
-- (a Postgres uuid array literal such as {6f9c...,0a1b...}) and app.principal_kind (staff for back-office requests,
-- system for jobs, seed builders and startup work, portal from R2a). Anything else, a missing setting or a malformed
-- list yields the empty scope: entity-owned rows are invisible (fail closed).
create or replace function platform_entity_scope() returns uuid[]
    language plpgsql
    stable
    parallel safe
    set search_path = pg_catalog, pg_temp
as
$fn$
declare
    uuid_re constant text := '[0-9A-Fa-f]{8}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{12}';
    kind             text := lower(btrim(coalesce(current_setting('app.principal_kind', true), '')));
    raw              text := btrim(coalesce(current_setting('app.entity_ids', true), ''));
begin
    if kind not in ('staff', 'system', 'portal') or raw = '' then
        return '{}'::uuid[];
    end if;
    if raw !~ ('^\{(' || uuid_re || '(,' || uuid_re || ')*)?\}$') then
        return '{}'::uuid[];
    end if;
    return raw::uuid[];
end
$fn$;
grant execute on function platform_entity_scope() to mizan_app;

-- Adds the RESTRICTIVE policy entity_scope to a table that already has the tenant policy (platform_enable_rls first):
-- rows whose entity_id is outside the transaction's entity scope are invisible and cannot be written. A nullable
-- entity_id (tenant-wide rows such as some documents and audit events) also lets rows with no entity through. The
-- scope is evaluated once per statement (an InitPlan), not per row.
create or replace function platform_enable_entity_rls(tbl regclass) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
declare
    nullable  boolean;
    predicate text;
begin
    select not a.attnotnull into nullable
    from pg_attribute a
    where a.attrelid = tbl and a.attname = 'entity_id' and a.attnum > 0 and not a.attisdropped;
    if not found then
        raise exception 'platform_enable_entity_rls: % has no entity_id column', tbl using errcode = '42703';
    end if;
    if not exists (select 1 from pg_policy p where p.polrelid = tbl and p.polname = 'tenant_isolation') then
        raise exception 'platform_enable_entity_rls: call platform_enable_rls(%) first', tbl using errcode = '55000';
    end if;

    predicate := 'entity_id = any ((select platform_entity_scope())::uuid[])';
    if nullable then
        predicate := 'entity_id is null or ' || predicate;
    end if;
    if exists (select 1 from pg_policy p where p.polrelid = tbl and p.polname = 'entity_scope') then
        execute format('drop policy entity_scope on %s', tbl);
    end if;
    execute format('create policy entity_scope on %s as restrictive using (%s) with check (%s)',
                   tbl, predicate, predicate);
end
$fn$;
revoke execute on function platform_enable_entity_rls(regclass) from public;

-- 2. Business calendars -----------------------------------------------------------------------------------------------
-- weekend_days are ISO day numbers (1 = Monday .. 7 = Sunday). holiday_names maps an ISO date to {"en": ..., "ar": ...}.
-- Java twin: app.mizan.platform.calendar.CalendarRules (same algorithm, BusinessCalendarIT compares them).
create table business_calendar (
    id            uuid        primary key,
    tenant_id     uuid        not null references tenant (id) on delete cascade,
    code          text        not null,
    name_en       text        not null,
    name_ar       text        not null,
    weekend_days  smallint[]  not null default '{5,6}',
    holiday_dates date[]      not null default '{}',
    holiday_names jsonb       not null default '{}'::jsonb check (jsonb_typeof(holiday_names) = 'object'),
    verify_note   text        null,
    created_at    timestamptz not null default now(),
    unique (tenant_id, code),
    constraint business_calendar_weekend_check check (
        cardinality(weekend_days) < 7
            and weekend_days <@ '{1,2,3,4,5,6,7}'::smallint[]
            and array_position(weekend_days, null) is null),
    constraint business_calendar_holidays_check check (array_position(holiday_dates, null) is null)
);
select platform_enable_rls('business_calendar');

-- d is a business day: not a weekend day and not a holiday of the calendar.
create or replace function platform_is_business_day(calendar uuid, d date) returns boolean
    language plpgsql
    stable
    strict
    set search_path = public, pg_temp
as
$fn$
declare
    weekend  smallint[];
    holidays date[];
begin
    select c.weekend_days, c.holiday_dates into weekend, holidays from business_calendar c where c.id = calendar;
    if not found then
        raise exception 'business calendar % does not exist', calendar using errcode = 'P0002';
    end if;
    return not (extract(isodow from d)::smallint = any (weekend)) and not (d = any (holidays));
end
$fn$;

-- The n-th business day after d (n > 0) or before d (n < 0); d itself when n = 0, business day or not.
create or replace function platform_add_business_days(calendar uuid, d date, n int) returns date
    language plpgsql
    stable
    strict
    set search_path = public, pg_temp
as
$fn$
declare
    weekend   smallint[];
    holidays  date[];
    result    date := d;
    direction int  := case when n < 0 then -1 else 1 end;
    remaining int  := abs(n);
begin
    select c.weekend_days, c.holiday_dates into weekend, holidays from business_calendar c where c.id = calendar;
    if not found then
        raise exception 'business calendar % does not exist', calendar using errcode = 'P0002';
    end if;
    while remaining > 0
        loop
            result := result + direction;
            if not (extract(isodow from result)::smallint = any (weekend)) and not (result = any (holidays)) then
                remaining := remaining - 1;
            end if;
        end loop;
    return result;
end
$fn$;

-- Business days in (a, b] when b >= a; minus the business days in (b, a] when b < a.
create or replace function platform_business_days_between(calendar uuid, a date, b date) returns int
    language plpgsql
    stable
    strict
    set search_path = public, pg_temp
as
$fn$
declare
    weekend  smallint[];
    holidays date[];
    lo       date := least(a, b);
    hi       date := greatest(a, b);
    counted  int;
begin
    select c.weekend_days, c.holiday_dates into weekend, holidays from business_calendar c where c.id = calendar;
    if not found then
        raise exception 'business calendar % does not exist', calendar using errcode = 'P0002';
    end if;
    if lo = hi then
        return 0;
    end if;
    select count(*)::int
    into counted
    from generate_series(1, hi - lo) as g(i)
    where not (extract(isodow from (lo + g.i))::smallint = any (weekend))
      and not ((lo + g.i) = any (holidays));
    return case when b >= a then counted else -counted end;
end
$fn$;

grant execute on function platform_is_business_day(uuid, date) to mizan_app;
grant execute on function platform_add_business_days(uuid, date, int) to mizan_app;
grant execute on function platform_business_days_between(uuid, date, date) to mizan_app;

-- 3. Legal entities and parties ----------------------------------------------------------------------------------------
-- A tenant owns one or more legal entities (EG01 in the seed). Entity-owned tables of every module reference them.
-- legal_entity itself is tenant-scoped only: every session of the tenant may read the entity list (EntityScope and the
-- entity switcher filter it); entity-owned rows are what the entity policy hides.
create table legal_entity (
    id                  uuid        primary key,
    tenant_id           uuid        not null references tenant (id) on delete cascade,
    code                text        not null,
    name_en             text        not null,
    name_ar             text        not null,
    country_pack        text        not null check (country_pack in ('EG', 'KSA')),
    mode                text        not null check (mode in ('FINANCE_OPS', 'BOOKS')),
    functional_currency char(3)     not null check (functional_currency ~ '^[A-Z]{3}$'),
    time_zone           text        not null,
    calendar_id         uuid        not null references business_calendar (id),
    cut_over_date       date        null,
    opening_period_end  date        null,
    go_live_state       text        not null default 'NOT_STARTED'
        check (go_live_state in ('NOT_STARTED', 'IMPORTED', 'TIED_OUT', 'APPROVED', 'POSTED')),
    settings            jsonb       not null default '{}'::jsonb check (jsonb_typeof(settings) = 'object'),
    version             int         not null default 0,
    created_at          timestamptz not null default now(),
    unique (tenant_id, code),
    constraint legal_entity_opening_check check (
        opening_period_end is null or cut_over_date is null or opening_period_end < cut_over_date)
);
create index legal_entity_calendar_idx on legal_entity (calendar_id);
select platform_enable_rls('legal_entity');

alter table tenant
    add constraint tenant_primary_entity_fk foreign key (primary_entity_id) references legal_entity (id);

-- The calendar of an entity, for module SQL: platform_add_business_days(platform_entity_calendar(:entity), :today, 3).
create or replace function platform_entity_calendar(entity uuid) returns uuid
    language sql
    stable
    strict
    set search_path = public, pg_temp
as
$fn$
select e.calendar_id from legal_entity e where e.id = entity
$fn$;
grant execute on function platform_entity_calendar(uuid) to mizan_app;

-- Counterparties shared by every entity of the tenant: couriers and aggregators (PROVIDER), suppliers, employees, the
-- tax authority, banks. A party with user_id is the portal identity of that user (R2a).
create table party (
    id              uuid        primary key,
    tenant_id       uuid        not null references tenant (id) on delete cascade,
    kind            text        not null
        check (kind in ('PROVIDER', 'SUPPLIER', 'EMPLOYEE', 'TAX_AUTHORITY', 'BANK', 'CUSTOMER_GROUP')),
    code            text        not null,
    name_en         text        not null,
    name_ar         text        not null,
    tax_id          text        null,
    email           text        null,
    user_id         uuid        null references app_user (id),
    manager_user_id uuid        null references app_user (id),
    settings        jsonb       not null default '{}'::jsonb check (jsonb_typeof(settings) = 'object'),
    version         int         not null default 0,
    created_at      timestamptz not null default now(),
    unique (tenant_id, code)
);
create index party_kind_idx on party (tenant_id, kind, code);
create index party_user_idx on party (user_id) where user_id is not null;
select platform_enable_rls('party');

-- 4. Approvals ----------------------------------------------------------------------------------------------------------
-- A policy decides, per entity and subject type, which permission each approval level needs. rules:
--   {"levels": [{"level": 1, "permission": "writeoffs:approve", "maxAmountMinor": 500000},
--               {"level": 2, "permission": "approvals:final"}],
--    "autoApproveCeilingMinor": 2000000}
-- A level applies when the amount exceeds the previous level's maxAmountMinor.
create table approval_policy (
    id             uuid        primary key,
    tenant_id      uuid        not null references tenant (id) on delete cascade,
    entity_id      uuid        not null references legal_entity (id),
    subject_type   text        not null check (subject_type ~ '^[A-Z][A-Z0-9_]*$'),
    version        int         not null check (version >= 1),
    effective_from date        not null,
    effective_to   date        null,
    state          text        not null check (state in ('DRAFT', 'PROPOSED', 'ACTIVE', 'SUPERSEDED')),
    rules          jsonb       not null
        check (jsonb_typeof(rules) = 'object' and jsonb_typeof(rules -> 'levels') = 'array'),
    proposed_by    uuid        null references app_user (id),
    approved_by    uuid        null references app_user (id),
    created_at     timestamptz not null default now(),
    unique (entity_id, subject_type, version),
    constraint approval_policy_validity_check check (effective_to is null or effective_to >= effective_from),
    constraint approval_policy_no_self_approval check (
        approved_by is null or proposed_by is null or approved_by <> proposed_by)
);
create index approval_policy_lookup_idx on approval_policy (tenant_id, entity_id, subject_type, state);
select platform_enable_rls('approval_policy');
select platform_enable_entity_rls('approval_policy');

-- One request per subject decision. current_level counts the levels approved so far; required_levels is fixed when the
-- request opens (0 = approved at once under the policy's auto-approve ceiling).
create table approval_request (
    id              uuid        primary key,
    tenant_id       uuid        not null references tenant (id) on delete cascade,
    entity_id       uuid        not null references legal_entity (id),
    subject_type    text        not null check (subject_type ~ '^[A-Z][A-Z0-9_]*$'),
    subject_id      uuid        not null,
    maker_id        uuid        not null references app_user (id),
    amount_minor    bigint      null,
    currency        char(3)     null check (currency ~ '^[A-Z]{3}$'),
    policy_id       uuid        null references approval_policy (id),
    policy_version  int         null,
    required_levels int         not null check (required_levels >= 0),
    current_level   int         not null default 0 check (current_level >= 0),
    state           text        not null check (state in ('PENDING', 'APPROVED', 'REJECTED', 'CANCELLED')),
    summary         text        not null,
    payload         jsonb       not null default '{}'::jsonb check (jsonb_typeof(payload) = 'object'),
    decided_at      timestamptz null,
    version         int         not null default 0,
    created_at      timestamptz not null default now(),
    constraint approval_request_amount_check check ((amount_minor is null) = (currency is null))
);
create unique index approval_request_pending_idx on approval_request (subject_type, subject_id) where state = 'PENDING';
create index approval_request_inbox_idx on approval_request (tenant_id, entity_id, state, created_at desc);
select platform_enable_rls('approval_request');
select platform_enable_entity_rls('approval_request');

create table approval_decision (
    id         uuid        primary key,
    tenant_id  uuid        not null references tenant (id) on delete cascade,
    entity_id  uuid        not null references legal_entity (id), -- the request's entity (checked by the guard)
    request_id uuid        not null references approval_request (id),
    level      int         not null check (level >= 1),
    decided_by uuid        not null references app_user (id),
    decision   text        not null check (decision in ('APPROVE', 'REJECT')),
    reason     text        null,
    threshold  jsonb       null,
    decided_at timestamptz not null default now(),
    created_at timestamptz not null default now(),
    unique (request_id, decided_by),
    unique (request_id, level)
);
select platform_enable_rls('approval_decision');
select platform_enable_entity_rls('approval_decision');

-- Segregation of duties, backed by the database: whoever made a request never decides it (MZ004). Runs as the caller,
-- so a decider who cannot see the request (other tenant, entity out of scope) cannot decide it either.
create or replace function platform_approval_decision_guard() returns trigger
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
declare
    request_maker  uuid;
    request_tenant uuid;
    request_entity uuid;
begin
    select r.maker_id, r.tenant_id, r.entity_id into request_maker, request_tenant, request_entity
    from approval_request r
    where r.id = new.request_id;
    if not found or request_tenant <> new.tenant_id or request_entity <> new.entity_id then
        raise exception 'approval request % is not visible to this transaction', new.request_id using errcode = 'P0002';
    end if;
    if new.decided_by = request_maker then
        raise exception 'the maker of an approval request cannot decide it'
            using errcode = 'MZ004',
                detail = json_build_object('rule', 'maker_cannot_decide', 'requestId', new.request_id)::text;
    end if;
    return new;
end
$fn$;
create trigger approval_decision_guard
    before insert or update on approval_decision
    for each row
execute function platform_approval_decision_guard();

alter table role_grant
    add constraint role_grant_approval_request_fk foreign key (approval_request_id) references approval_request (id);

-- audit events may name the legal entity they belong to
alter table audit_event
    add constraint audit_event_entity_fk foreign key (entity_id) references legal_entity (id);
select platform_enable_entity_rls('audit_event');

-- 5. Idempotency keys, connectors, webhook inbox ----------------------------------------------------------------------
-- Commands from outside input carry an Idempotency-Key; the first response is stored and replayed (24 h retention).
create table idempotency_key (
    tenant_id       uuid        not null references tenant (id) on delete cascade,
    scope           text        not null,
    key             text        not null check (length(key) between 1 and 255),
    fingerprint     text        not null,
    response_status int         null,
    response_body   jsonb       null,
    created_at      timestamptz not null default now(),
    primary key (tenant_id, scope, key)
);
create index idempotency_key_created_idx on idempotency_key (created_at);
select platform_enable_rls('idempotency_key');

-- Mock connectors only (nothing leaves the machine). Secrets are AES-GCM ciphertext under MIZAN_DATA_KEY.
create table connector (
    id                uuid        primary key,
    tenant_id         uuid        not null references tenant (id) on delete cascade,
    kind              text        not null check (kind in ('SHOPIFY_MOCK', 'COURIER_FEED_MOCK', 'FX_MOCK')),
    code              text        not null,
    name              text        not null,
    state             text        not null default 'ACTIVE' check (state in ('ACTIVE', 'PAUSED', 'DISABLED')),
    config            jsonb       not null default '{}'::jsonb check (jsonb_typeof(config) = 'object'),
    secret_ciphertext bytea       null,
    secret_key_id     text        null,
    version           int         not null default 0,
    created_at        timestamptz not null default now(),
    unique (tenant_id, code)
);
select platform_enable_rls('connector');

create table webhook_inbox (
    id                uuid        primary key,
    tenant_id         uuid        not null references tenant (id) on delete cascade,
    connector_id      uuid        not null references connector (id),
    provider_event_id text        not null,
    topic             text        not null,
    received_at       timestamptz not null default now(),
    signature_ok      boolean     not null,
    payload           jsonb       not null,
    status            text        not null default 'RECEIVED'
        check (status in ('RECEIVED', 'PROCESSED', 'FAILED', 'DUPLICATE')),
    attempts          int         not null default 0 check (attempts >= 0),
    last_error        text        null,
    processed_at      timestamptz null,
    created_at        timestamptz not null default now(),
    unique (tenant_id, connector_id, provider_event_id)
);
create index webhook_inbox_status_idx on webhook_inbox (tenant_id, status, received_at desc);
select platform_enable_rls('webhook_inbox');

-- 6. Documents -----------------------------------------------------------------------------------------------------------
-- Metadata per tenant (and entity, when the document belongs to one); bytes live once per SHA-256 in document_blob.
-- subject_key is a stable business key (e.g. export:{target}:{entityId}:{period}:{version}), unique per tenant.
create table document_blob (
    sha256     bytea       primary key check (length(sha256) = 32),
    bytes      bytea       not null,
    size_bytes bigint      not null check (size_bytes >= 0),
    created_at timestamptz not null default now(),
    constraint document_blob_size_check check (size_bytes = length(bytes))
);
-- No tenant, no RLS: the application role gets no privilege at all. platform_put_blob / platform_read_document below
-- are the only ways in and out.
revoke all on document_blob from mizan_app;

create table document (
    id           uuid        primary key,
    tenant_id    uuid        not null references tenant (id) on delete cascade,
    entity_id    uuid        null references legal_entity (id),
    kind         text        not null
        check (kind in ('UPLOAD', 'EVIDENCE_PACK', 'EVIDENCE_CSV', 'EMAIL', 'EXPORT', 'PRINT', 'SAMPLE')),
    subject_type text        null,
    subject_id   uuid        null,
    subject_key  text        null,
    file_name    text        not null,
    content_type text        not null,
    size_bytes   bigint      not null check (size_bytes between 0 and 26214400),
    sha256       bytea       not null references document_blob (sha256),
    metadata     jsonb       not null default '{}'::jsonb check (jsonb_typeof(metadata) = 'object'),
    created_by   uuid        null references app_user (id),
    created_at   timestamptz not null default now()
);
create unique index document_subject_key_idx on document (tenant_id, subject_key) where subject_key is not null;
create index document_subject_idx on document (tenant_id, subject_type, subject_id);
create index document_sha_idx on document (sha256);
select platform_enable_rls('document');
select platform_enable_entity_rls('document');

-- Stores bytes under their SHA-256 (idempotent: the same content is stored once). Refuses a digest that does not match
-- the bytes, content over 25 MB, and callers without a bound tenant. Returns true when the blob was new.
create or replace function platform_put_blob(sha bytea, bytes bytea) returns boolean
    language plpgsql
    security definer
    set search_path = public, pg_temp
as
$fn$
begin
    if sha is null or bytes is null then
        raise exception 'platform_put_blob: sha and bytes are required' using errcode = '22004';
    end if;
    if nullif(current_setting('app.tenant_id', true), '') is null then
        raise exception 'platform_put_blob: no tenant is bound to this transaction' using errcode = '42501';
    end if;
    if length(bytes) > 26214400 then
        raise exception 'platform_put_blob: content exceeds 25 MB' using errcode = '22023';
    end if;
    if sha256(bytes) <> sha then
        raise exception 'platform_put_blob: the digest does not match the content' using errcode = '22023';
    end if;
    insert into document_blob (sha256, bytes, size_bytes) values (sha, bytes, length(bytes)) on conflict do nothing;
    return found;
end
$fn$;
revoke execute on function platform_put_blob(bytea, bytea) from public;
grant execute on function platform_put_blob(bytea, bytea) to mizan_app;

-- The content of a document the caller may see: same tenant as the transaction and, for an entity document, an entity
-- inside the transaction's entity scope (ADR-010). Anything else is reported as missing (P0002).
create or replace function platform_read_document(document_id uuid) returns bytea
    language plpgsql
    stable
    security definer
    set search_path = public, pg_temp
as
$fn$
declare
    caller_tenant uuid := nullif(current_setting('app.tenant_id', true), '')::uuid;
    content_sha   bytea;
    content       bytea;
begin
    if caller_tenant is null then
        raise exception 'platform_read_document: no tenant is bound to this transaction' using errcode = '42501';
    end if;
    select d.sha256 into content_sha
    from document d
    where d.id = document_id
      and d.tenant_id = caller_tenant
      and (d.entity_id is null or d.entity_id = any (platform_entity_scope()));
    if not found then
        raise exception 'platform_read_document: document % not found', document_id using errcode = 'P0002';
    end if;
    select b.bytes into content from document_blob b where b.sha256 = content_sha;
    if not found then
        raise exception 'platform_read_document: the content of document % is missing', document_id
            using errcode = 'P0002';
    end if;
    return content;
end
$fn$;
revoke execute on function platform_read_document(uuid) from public;
grant execute on function platform_read_document(uuid) to mizan_app;

-- 7. Clone steps --------------------------------------------------------------------------------------------------------
-- Ordinals (docs/spec/platform.md): app_user 0 (V1), business_calendar 100, legal_entity 110, party 120,
-- approval_policy 130, approval_request 140, approval_decision 150, role_grant 160 (V1), connector 170,
-- webhook_inbox 180, document 190, audit_event 900 (V1). Not cloned: idempotency_key (a replay cache of requests made
-- in the seed), work_item (no tenant RLS; a sandbox starts with an empty queue), document_blob (shared by content).
-- Subject ids are remapped like every id: module clone steps derive sandbox ids with the same remap_id().
create or replace function clone_platform_business_calendar(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    insert into business_calendar (id, tenant_id, code, name_en, name_ar, weekend_days, holiday_dates, holiday_names,
                                   verify_note, created_at)
    select remap_id(c.id, target), target, c.code, c.name_en, c.name_ar, c.weekend_days, c.holiday_dates,
           c.holiday_names, c.verify_note, c.created_at
    from business_calendar c
    where c.tenant_id = seed;
end
$fn$;

create or replace function clone_platform_legal_entity(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    insert into legal_entity (id, tenant_id, code, name_en, name_ar, country_pack, mode, functional_currency,
                              time_zone, calendar_id, cut_over_date, opening_period_end, go_live_state, settings,
                              version, created_at)
    select remap_id(e.id, target), target, e.code, e.name_en, e.name_ar, e.country_pack, e.mode,
           e.functional_currency, e.time_zone, remap_id(e.calendar_id, target), e.cut_over_date,
           e.opening_period_end, e.go_live_state, e.settings, e.version, e.created_at
    from legal_entity e
    where e.tenant_id = seed;
end
$fn$;

create or replace function clone_platform_party(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    insert into party (id, tenant_id, kind, code, name_en, name_ar, tax_id, email, user_id, manager_user_id, settings,
                       version, created_at)
    select remap_id(p.id, target), target, p.kind, p.code, p.name_en, p.name_ar, p.tax_id, p.email,
           remap_id(p.user_id, target), remap_id(p.manager_user_id, target), p.settings, p.version, p.created_at
    from party p
    where p.tenant_id = seed;
end
$fn$;

create or replace function clone_platform_approval_policy(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    insert into approval_policy (id, tenant_id, entity_id, subject_type, version, effective_from, effective_to, state,
                                 rules, proposed_by, approved_by, created_at)
    select remap_id(p.id, target), target, remap_id(p.entity_id, target), p.subject_type, p.version,
           p.effective_from, p.effective_to, p.state, p.rules, remap_id(p.proposed_by, target),
           remap_id(p.approved_by, target), p.created_at
    from approval_policy p
    where p.tenant_id = seed;
end
$fn$;

create or replace function clone_platform_approval_request(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    insert into approval_request (id, tenant_id, entity_id, subject_type, subject_id, maker_id, amount_minor, currency,
                                  policy_id, policy_version, required_levels, current_level, state, summary, payload,
                                  decided_at, version, created_at)
    select remap_id(r.id, target), target, remap_id(r.entity_id, target), r.subject_type,
           remap_id(r.subject_id, target), remap_id(r.maker_id, target), r.amount_minor, r.currency,
           remap_id(r.policy_id, target), r.policy_version, r.required_levels, r.current_level, r.state, r.summary,
           r.payload, r.decided_at, r.version, r.created_at
    from approval_request r
    where r.tenant_id = seed;
end
$fn$;

create or replace function clone_platform_approval_decision(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    insert into approval_decision (id, tenant_id, entity_id, request_id, level, decided_by, decision, reason, threshold,
                                   decided_at, created_at)
    select remap_id(d.id, target), target, remap_id(d.entity_id, target), remap_id(d.request_id, target), d.level,
           remap_id(d.decided_by, target),
           d.decision, d.reason, d.threshold, d.decided_at, d.created_at
    from approval_decision d
    where d.tenant_id = seed;
end
$fn$;

create or replace function clone_platform_connector(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    insert into connector (id, tenant_id, kind, code, name, state, config, secret_ciphertext, secret_key_id, version,
                           created_at)
    select remap_id(c.id, target), target, c.kind, c.code, c.name, c.state,
           ledger_clone_remap_json(c.config, target), c.secret_ciphertext, -- the config names its entity
           c.secret_key_id, c.version, c.created_at
    from connector c
    where c.tenant_id = seed;
end
$fn$;

create or replace function clone_platform_webhook_inbox(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    insert into webhook_inbox (id, tenant_id, connector_id, provider_event_id, topic, received_at, signature_ok, payload,
                               status, attempts, last_error, processed_at, created_at)
    select remap_id(w.id, target), target, remap_id(w.connector_id, target), w.provider_event_id, w.topic,
           w.received_at, w.signature_ok, w.payload, w.status, w.attempts, w.last_error, w.processed_at, w.created_at
    from webhook_inbox w
    where w.tenant_id = seed;
end
$fn$;

create or replace function clone_platform_document(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    insert into document (id, tenant_id, entity_id, kind, subject_type, subject_id, subject_key, file_name,
                          content_type, size_bytes, sha256, metadata, created_by, created_at)
    select remap_id(d.id, target), target, remap_id(d.entity_id, target), d.kind, d.subject_type,
           remap_id(d.subject_id, target), d.subject_key, d.file_name, d.content_type, d.size_bytes, d.sha256,
           d.metadata, remap_id(d.created_by, target), d.created_at
    from document d
    where d.tenant_id = seed;
end
$fn$;

-- role_grant and audit_event live in V1; their steps are defined here, after the tables they reference.
create or replace function clone_platform_role_grant(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    insert into role_grant (id, tenant_id, user_id, role, entity_ids, valid_from, valid_to, amount_cap_minor,
                            granted_by, state, approval_request_id, created_at)
    select remap_id(g.id, target), target, remap_id(g.user_id, target), g.role,
           -- null (every entity) stays null; an empty list stays empty
           case
               when g.entity_ids is null then null
               else coalesce((select array_agg(remap_id(x.e, target) order by x.o)
                              from unnest(g.entity_ids) with ordinality as x(e, o)), '{}'::uuid[])
               end,
           g.valid_from, g.valid_to, g.amount_cap_minor, remap_id(g.granted_by, target), g.state,
           remap_id(g.approval_request_id, target), g.created_at
    from role_grant g
    where g.tenant_id = seed;
end
$fn$;

-- The seed's history travels with the sandbox. A subject id that is a uuid is remapped like every other id (the seed
-- tenant's own id becomes the sandbox's); created_xid restarts, the R2 hash chain is not copied.
create or replace function clone_platform_audit_event(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    insert into audit_event (id, tenant_id, entity_id, at, actor_user_id, actor_kind, actor_role, action, subject_type,
                             subject_id, summary, data, correlation_id)
    select remap_id(a.id, target), target, remap_id(a.entity_id, target), a.at, remap_id(a.actor_user_id, target),
           a.actor_kind, a.actor_role, a.action, a.subject_type,
           case
               when a.subject_id = seed::text then target::text
               when a.subject_id ~ '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$'
                   then remap_id(a.subject_id::uuid, target)::text
               else a.subject_id
               end,
           a.summary, a.data, a.correlation_id
    from audit_event a
    where a.tenant_id = seed;
end
$fn$;

revoke execute on function clone_platform_business_calendar(uuid, uuid) from public;
revoke execute on function clone_platform_legal_entity(uuid, uuid) from public;
revoke execute on function clone_platform_party(uuid, uuid) from public;
revoke execute on function clone_platform_approval_policy(uuid, uuid) from public;
revoke execute on function clone_platform_approval_request(uuid, uuid) from public;
revoke execute on function clone_platform_approval_decision(uuid, uuid) from public;
revoke execute on function clone_platform_connector(uuid, uuid) from public;
revoke execute on function clone_platform_webhook_inbox(uuid, uuid) from public;
revoke execute on function clone_platform_document(uuid, uuid) from public;
revoke execute on function clone_platform_role_grant(uuid, uuid) from public;
revoke execute on function clone_platform_audit_event(uuid, uuid) from public;

insert into tenant_clone_step (ordinal, module, clone_fn) values
    (100, 'platform', 'clone_platform_business_calendar'),
    (110, 'platform', 'clone_platform_legal_entity'),
    (120, 'platform', 'clone_platform_party'),
    (130, 'platform', 'clone_platform_approval_policy'),
    (140, 'platform', 'clone_platform_approval_request'),
    (150, 'platform', 'clone_platform_approval_decision'),
    (160, 'platform', 'clone_platform_role_grant'),
    (170, 'platform', 'clone_platform_connector'),
    (180, 'platform', 'clone_platform_webhook_inbox'),
    (190, 'platform', 'clone_platform_document'),
    (900, 'platform', 'clone_platform_audit_event');
