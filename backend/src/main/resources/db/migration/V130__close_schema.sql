-- V130: close (docs/spec/r2b.md 2.1, 7.2, 7.4). Close tasks per period and recurring journals. No DELETE grant.

create schema close;
grant usage on schema close to mizan_app;
alter default privileges in schema close grant select, insert, update on tables to mizan_app;

create function close.fn_lines_balanced(lines jsonb, total_minor bigint) returns boolean
    language sql
    immutable
as
$fn$
select jsonb_typeof(lines) = 'array'
           and jsonb_array_length(lines) between 2 and 20
           and not exists (select 1
                           from jsonb_array_elements(lines) l
                           where jsonb_typeof(l) <> 'object'
                              or coalesce(l ->> 'side', '') not in ('DEBIT', 'CREDIT')
                              or jsonb_typeof(l -> 'amountMinor') is distinct from 'number'
                              or (l ->> 'amountMinor')::numeric <= 0)
           and coalesce((select sum((l ->> 'amountMinor')::bigint)
                         from jsonb_array_elements(lines) l
                         where l ->> 'side' = 'DEBIT'), -1) = total_minor
           and coalesce((select sum((l ->> 'amountMinor')::bigint)
                         from jsonb_array_elements(lines) l
                         where l ->> 'side' = 'CREDIT'), -1) = total_minor
$fn$;

create table close.close_task (
    id                    uuid        primary key,
    tenant_id             uuid        not null references tenant (id) on delete cascade,
    entity_id             uuid        not null references legal_entity (id),
    period_id             uuid        not null,
    period_code           text        not null,
    task_key              text        not null,
    kind                  text        not null,
    check_key             text        null,
    procedure             text        null check (procedure in ('ACCRUALS', 'FX_REVALUATION', 'INVENTORY_TRUE_UP')),
    name_en               text        not null,
    name_ar               text        not null,
    ordinal               int         not null,
    required              boolean     not null,
    severity              text        not null check (severity in ('BLOCKING', 'INFO')),
    due_on                date        not null,
    owner_role            text        not null,
    state                 text        not null default 'NOT_STARTED'
        check (state in ('NOT_STARTED', 'IN_PROGRESS', 'DONE', 'BLOCKED', 'WAIVED')),
    last_check_status     text        null check (last_check_status in ('PASS', 'FAIL', 'WARN', 'PENDING',
                                                                        'NOT_APPLICABLE')),
    last_check_violations bigint      null,
    last_check_evidence   jsonb       null check (last_check_evidence is null
        or (jsonb_typeof(last_check_evidence) = 'array' and jsonb_array_length(last_check_evidence) <= 50)),
    last_checked_at       timestamptz null,
    last_checked_by       uuid        null references app_user (id),
    data                  jsonb       not null default '{}'::jsonb check (jsonb_typeof(data) = 'object'),
    waiver_approval_id    uuid        null references approval_request (id),
    waiver_reason         text        null,
    blocked_reason        text        null,
    note                  text        null,
    completed_by          uuid        null references app_user (id),
    completed_at          timestamptz null,
    version               int         not null default 0,
    created_at            timestamptz not null,
    constraint close_task_key unique (tenant_id, entity_id, period_id, task_key),
    constraint close_task_kind_check check (kind in ('CHECK', 'PROCEDURE', 'MANUAL') and (kind = 'CHECK') = (check_key is not null)
        and (kind = 'PROCEDURE') = (procedure is not null)),
    constraint close_task_waiver_check check (state <> 'WAIVED'
        or (waiver_approval_id is not null and waiver_reason is not null))
);
comment on table close.close_task is 'R2b: month-end close checklist tasks per entity and period.';
select platform_enable_rls('close.close_task');
select platform_enable_entity_rls('close.close_task');

create function close.fn_close_task_guard() returns trigger
    language plpgsql
    security invoker
    set search_path = close, public, pg_temp
as
$fn$
declare
    pstatus text;
begin
    select p.status into pstatus from ledger.v_fiscal_period p where p.id = old.period_id;
    if pstatus = 'CLOSED' then
        raise exception 'period % is closed', old.period_id
            using errcode = 'MZ001', detail = json_build_object('periodId', old.period_id)::text;
    end if;
    if new.state is distinct from old.state then
        if not ((old.state = 'NOT_STARTED' and new.state in ('IN_PROGRESS', 'DONE', 'BLOCKED', 'WAIVED'))
            or (old.state = 'IN_PROGRESS' and new.state in ('DONE', 'BLOCKED', 'WAIVED'))
            or (old.state = 'BLOCKED' and new.state in ('IN_PROGRESS', 'DONE', 'WAIVED'))
            or (old.state = 'DONE' and new.state = 'BLOCKED')) then
            raise exception 'task % cannot move from % to %', old.id, old.state, new.state
                using errcode = 'MZ024', detail = json_build_object('rule', 'illegal_transition', 'taskId', old.id)::text;
        end if;
        if new.state = 'WAIVED' and not exists (select 1
                                                from public.v_approval_request r
                                                where r.id = new.waiver_approval_id
                                                  and r.state = 'APPROVED'
                                                  and r.subject_type = 'CLOSE_WAIVER'
                                                  and r.subject_id = new.id) then
            raise exception 'waiver of task % is not approved', old.id
                using errcode = 'MZ024', detail = json_build_object('rule', 'waiver_not_approved', 'taskId', old.id)::text;
        end if;
        if new.state = 'DONE' and new.kind = 'CHECK'
            and coalesce(new.last_check_status, '') not in ('PASS', 'NOT_APPLICABLE') then
            raise exception 'check of task % has not passed', old.id
                using errcode = 'MZ024', detail = json_build_object('rule', 'check_not_passed', 'taskId', old.id)::text;
        end if;
    end if;
    return new;
end
$fn$;
create trigger close_task_guard
    before update on close.close_task
    for each row
execute function close.fn_close_task_guard();

create table close.recurring_journal (
    id             uuid        primary key,
    tenant_id      uuid        not null references tenant (id) on delete cascade,
    entity_id      uuid        not null references legal_entity (id),
    code           text        not null check (code ~ '^[A-Z0-9-]{3,40}$'),
    revision       int         not null check (revision >= 1),
    name_en        text        not null,
    name_ar        text        not null,
    kind           text        not null check (kind in ('RECURRING', 'ACCRUAL', 'DEPRECIATION')),
    currency       char(3)     not null check (currency ~ '^[A-Z]{3}$'),
    day_of_period  smallint    not null check (day_of_period between 1 and 31),
    auto_reverse   boolean     not null,
    lines          jsonb       not null,
    total_minor    bigint      not null,
    effective_from date        not null,
    effective_to   date        null,
    state          text        not null default 'DRAFT' check (state in ('DRAFT', 'ACTIVE', 'RETIRED')),
    supersedes_id  uuid        null references close.recurring_journal (id),
    created_by     uuid        not null references app_user (id),
    activated_by   uuid        null references app_user (id),
    activated_at   timestamptz null,
    retired_by     uuid        null references app_user (id),
    retired_at     timestamptz null,
    version        int         not null default 0,
    created_at     timestamptz not null,
    constraint recurring_journal_revision_key unique (tenant_id, entity_id, code, revision),
    constraint recurring_journal_balanced_check check (close.fn_lines_balanced(lines, total_minor)),
    constraint recurring_journal_no_self_activation check (activated_by is null or activated_by <> created_by),
    constraint recurring_journal_active_check check (state = 'DRAFT' or activated_by is not null
        or (state = 'RETIRED' and retired_at is not null)),
    constraint recurring_journal_effective_check check (effective_to is null or effective_to >= effective_from)
);
create unique index recurring_journal_one_active on close.recurring_journal (tenant_id, entity_id, code)
    where state = 'ACTIVE';
comment on table close.recurring_journal is 'R2b: recurring, accrual and depreciation journal templates.';
select platform_enable_rls('close.recurring_journal');
select platform_enable_entity_rls('close.recurring_journal');

create function close.fn_recurring_journal_guard() returns trigger
    language plpgsql
    security invoker
    set search_path = close, public, pg_temp
as
$fn$
begin
    if old.state <> 'DRAFT'
        and ((to_jsonb(new) - array ['state', 'retired_by', 'retired_at', 'effective_to', 'version'])
                 is distinct from (to_jsonb(old) - array ['state', 'retired_by', 'retired_at', 'effective_to', 'version'])
            or (new.state is distinct from old.state and not (old.state = 'ACTIVE' and new.state = 'RETIRED'))) then
        raise exception 'recurring journal % is frozen', old.id
            using errcode = 'MZ008', detail = json_build_object('table', 'close.recurring_journal', 'id', old.id,
                                                                'rule', 'recurring_journal_frozen')::text;
    end if;
    return new;
end
$fn$;
create trigger recurring_journal_guard
    before update on close.recurring_journal
    for each row
execute function close.fn_recurring_journal_guard();

create function public.clone_close_close_task(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    insert into close.close_task (id, tenant_id, entity_id, period_id, period_code, task_key, kind, check_key,
                                  procedure, name_en, name_ar, ordinal, required, severity, due_on, owner_role, state,
                                  last_check_status, last_check_violations, last_check_evidence, last_checked_at,
                                  last_checked_by, data, waiver_approval_id, waiver_reason, blocked_reason, note,
                                  completed_by, completed_at, version, created_at)
    select remap_id(t.id, target), target, remap_id(t.entity_id, target), remap_id(t.period_id, target),
           t.period_code, t.task_key, t.kind, t.check_key, t.procedure, t.name_en, t.name_ar, t.ordinal, t.required,
           t.severity, t.due_on, t.owner_role, t.state, t.last_check_status, t.last_check_violations,
           t.last_check_evidence, t.last_checked_at, remap_id(t.last_checked_by, target), t.data,
           remap_id(t.waiver_approval_id, target), t.waiver_reason, t.blocked_reason, t.note,
           remap_id(t.completed_by, target), t.completed_at, t.version, t.created_at
    from close.close_task t
    where t.tenant_id = seed;
end
$fn$;

create function public.clone_close_recurring_journal(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    insert into close.recurring_journal (id, tenant_id, entity_id, code, revision, name_en, name_ar, kind, currency,
                                         day_of_period, auto_reverse, lines, total_minor, effective_from,
                                         effective_to, state, supersedes_id, created_by, activated_by, activated_at,
                                         retired_by, retired_at, version, created_at)
    select remap_id(r.id, target), target, remap_id(r.entity_id, target), r.code, r.revision, r.name_en, r.name_ar,
           r.kind, r.currency, r.day_of_period, r.auto_reverse, r.lines, r.total_minor, r.effective_from,
           r.effective_to, r.state, remap_id(r.supersedes_id, target), remap_id(r.created_by, target),
           remap_id(r.activated_by, target), r.activated_at, remap_id(r.retired_by, target), r.retired_at, r.version,
           r.created_at
    from close.recurring_journal r
    where r.tenant_id = seed
    order by r.revision;
end
$fn$;
revoke execute on function public.clone_close_close_task(uuid, uuid) from public;
revoke execute on function public.clone_close_recurring_journal(uuid, uuid) from public;
insert into tenant_clone_step (ordinal, module, clone_fn) values
    (13000, 'close', 'clone_close_close_task'),
    (13010, 'close', 'clone_close_recurring_journal');
