-- V126: VAT and WHT returns (docs/spec/r2b.md 2.2, 7.3). Clone step 12100.

create table tax.vat_return (
    id                    uuid        primary key,
    tenant_id             uuid        not null references tenant (id) on delete cascade,
    entity_id             uuid        not null references legal_entity (id),
    kind                  text        not null check (kind in ('VAT', 'WHT')),
    authority_party_id    uuid        not null references party (id),
    period_id             uuid        not null,
    period_code           text        not null,
    period_start          date        not null,
    period_end            date        not null,
    state                 text        not null default 'DRAFT' check (state in ('DRAFT', 'REVIEWED', 'LOCKED', 'FILED')),
    prev_return_id        uuid        null references tax.vat_return (id),
    box_map               text        not null check (box_map in ('EG-VAT-v1', 'EG-WHT-v1', 'NONE')),
    boxes                 jsonb       not null default '[]'::jsonb check (jsonb_typeof(boxes) = 'array'),
    coverage_resolutions  jsonb       not null default '[]'::jsonb check (jsonb_typeof(coverage_resolutions) = 'array'),
    built_by              uuid        not null references app_user (id),
    built_at              timestamptz not null,
    built_on              date        not null,
    reviewed_by           uuid        null references app_user (id),
    reviewed_at           timestamptz null,
    locked_by             uuid        null references app_user (id),
    locked_at             timestamptz null,
    locked_on             date        null,
    watermark_seq         bigint      null,
    prev_watermark_seq    bigint      null,
    prev_period_end       date        null,
    snapshot              jsonb       null,
    snapshot_sha256       bytea       null check (octet_length(snapshot_sha256) = 32),
    net_minor             bigint      null,
    currency              char(3)     not null check (currency ~ '^[A-Z]{3}$'),
    settlement_event_key  text        null,
    payment_open_item_key text        null,
    due_on                date        null,
    filed_by              uuid        null references app_user (id),
    filed_at              timestamptz null,
    filed_on              date        null,
    filing_reference      text        null,
    version               int         not null default 0,
    created_at            timestamptz not null,
    constraint vat_return_period_key unique (tenant_id, entity_id, kind, period_id),
    constraint vat_return_lock_check check ((state in ('LOCKED', 'FILED')) = (snapshot is not null
        and snapshot_sha256 is not null and watermark_seq is not null and locked_by is not null)),
    constraint vat_return_filed_check check (state <> 'FILED' or (filing_reference is not null
        and length(btrim(filing_reference)) between 3 and 64 and filed_by is not null))
);
comment on table tax.vat_return is 'R2b: VAT returns per month and WHT returns per quarter, locked with a snapshot.';
select platform_enable_rls('tax.vat_return');
select platform_enable_entity_rls('tax.vat_return');
revoke delete on tax.vat_return from mizan_app;

create function tax.fn_vat_return_guard() returns trigger
    language plpgsql
    security invoker
    set search_path = tax, public, pg_temp
as
$fn$
begin
    if tg_op = 'DELETE' and pg_trigger_depth() > 1 then
        return old; -- the cascade of a deleted sandbox tenant
    end if;
    if old.state = 'FILED'
        or (old.state = 'LOCKED' and (tg_op = 'DELETE' or new.state <> 'FILED'
            or (row_to_json(new)::jsonb - array ['state', 'filed_by', 'filed_at', 'filed_on', 'filing_reference', 'version'])
                is distinct from
               (row_to_json(old)::jsonb - array ['state', 'filed_by', 'filed_at', 'filed_on', 'filing_reference', 'version']))) then
        raise exception 'return % is locked', old.id
            using errcode = 'MZ022', detail = json_build_object('returnId', old.id)::text;
    end if;
    if tg_op = 'DELETE' then
        return old;
    end if;
    return new;
end
$fn$;
create trigger vat_return_guard
    before update or delete on tax.vat_return
    for each row
execute function tax.fn_vat_return_guard();

create function tax.fn_vat_return_order() returns trigger
    language plpgsql
    security invoker
    set search_path = tax, public, pg_temp
as
$fn$
declare
    earlier uuid;
begin
    if new.state = 'LOCKED' and old.state <> 'LOCKED' then
        select r.id into earlier
        from tax.vat_return r
        where r.entity_id = new.entity_id
          and r.kind = new.kind
          and r.period_end < new.period_end
          and r.state in ('DRAFT', 'REVIEWED')
        order by r.period_end
        limit 1;
        if earlier is not null then
            raise exception 'return % cannot lock before %', new.id, earlier
                using errcode = 'MZ021',
                    detail = json_build_object('returnId', new.id, 'previousReturnId', earlier)::text;
        end if;
    end if;
    return new;
end
$fn$;
create trigger vat_return_order
    before update of state on tax.vat_return
    for each row
execute function tax.fn_vat_return_order();

create function public.clone_tax_vat_return(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    insert into tax.vat_return (id, tenant_id, entity_id, kind, authority_party_id, period_id, period_code,
                                period_start, period_end, state, prev_return_id, box_map, boxes, coverage_resolutions,
                                built_by, built_at, built_on, reviewed_by, reviewed_at, locked_by, locked_at,
                                locked_on, watermark_seq, prev_watermark_seq, prev_period_end, snapshot,
                                snapshot_sha256, net_minor, currency, settlement_event_key, payment_open_item_key,
                                due_on, filed_by, filed_at, filed_on, filing_reference, version, created_at)
    select remap_id(r.id, target), target, remap_id(r.entity_id, target), r.kind,
           remap_id(r.authority_party_id, target), remap_id(r.period_id, target), r.period_code, r.period_start,
           r.period_end, r.state, remap_id(r.prev_return_id, target), r.box_map, r.boxes, r.coverage_resolutions,
           remap_id(r.built_by, target), r.built_at, r.built_on, remap_id(r.reviewed_by, target), r.reviewed_at,
           remap_id(r.locked_by, target), r.locked_at, r.locked_on, r.watermark_seq, r.prev_watermark_seq,
           r.prev_period_end, r.snapshot, r.snapshot_sha256, r.net_minor, r.currency, r.settlement_event_key,
           r.payment_open_item_key, r.due_on, remap_id(r.filed_by, target), r.filed_at, r.filed_on,
           r.filing_reference, r.version, r.created_at
    from tax.vat_return r
    where r.tenant_id = seed
    order by r.period_end;
end
$fn$;
revoke execute on function public.clone_tax_vat_return(uuid, uuid) from public;
insert into tenant_clone_step (ordinal, module, clone_fn) values (12100, 'tax', 'clone_tax_vat_return');
