-- V25: tax module (lane A, R1 part) - schema tax, the effective-dated tax codes, their view and clone step.
-- Design: docs/spec/ledger.md section 10. Behaviour: PRODUCT.md 3 (module 9); contract: SPEC 5.2.

create schema tax;
comment on schema tax is 'Tax module: effective-dated tax codes per country pack (R1); VAT returns and e-invoice evidence (R2b).';

grant usage on schema tax to mizan_app;
alter default privileges in schema tax grant select on tables to mizan_app;

create table tax.tax_code
(
    id             uuid primary key,
    tenant_id      uuid        not null references tenant (id) on delete cascade,
    country_pack   text        not null,              -- 'EG', 'KSA'
    code           text        not null,              -- 'EG-VAT-14'
    name_en        text        not null,
    name_ar        text        not null,
    rate_bp        int         not null,              -- rate in basis points: 1400 = 14.00 %
    kind           text        not null,              -- OUTPUT, INPUT, INPUT_PENDING, EXEMPT, REVERSE_CHARGE
    effective_from date        not null,              -- first document date the rate applies to
    effective_to   date,                              -- last document date; null = open-ended
    source         text        not null,              -- legal source of the rate (law, article, authority notice)
    last_verified  date        not null,              -- business date a person last checked the source
    verify_note    text,                              -- caveat shown next to the rate ('verify per client')
    version        int         not null default 0,
    created_at     timestamptz not null,              -- wall-clock time, set by the service (AppClock.instant())
    constraint tax_code_code_from_key unique (tenant_id, code, effective_from),
    constraint tax_code_code_check check (code ~ '^[A-Z]{2,3}-[A-Z0-9-]{2,30}$'),
    constraint tax_code_country_check check (country_pack in ('EG', 'KSA')),
    constraint tax_code_rate_check check (rate_bp between 0 and 10000),
    constraint tax_code_kind_check check (kind in ('OUTPUT', 'INPUT', 'INPUT_PENDING', 'EXEMPT', 'REVERSE_CHARGE')),
    constraint tax_code_exempt_check check (kind <> 'EXEMPT' or rate_bp = 0),
    constraint tax_code_effective_check check (effective_to is null or effective_to >= effective_from)
);
comment on table tax.tax_code is
    'Tax codes per tenant and country pack, effective-dated: a rate change closes the old row (effective_to) and adds a new one. Seeded from resources tax/<pack>-tax-codes.json (build phase).';

select platform_enable_rls('tax.tax_code');

grant select, insert on tax.tax_code to mizan_app;
grant update (name_en, name_ar, effective_to, last_verified, verify_note, version) on tax.tax_code to mizan_app;

create view tax.v_tax_code with (security_invoker = true) as
select t.tenant_id,
       t.id,
       t.country_pack,
       t.code,
       t.name_en,
       t.name_ar,
       t.rate_bp,
       t.kind,            -- OUTPUT, INPUT, INPUT_PENDING, EXEMPT, REVERSE_CHARGE
       t.effective_from,
       t.effective_to,
       t.source,
       t.last_verified,
       t.verify_note
from tax.tax_code t;
comment on view tax.v_tax_code is 'Tax codes with rates and their sources (read-only contract for postingrules, settlement and reporting).';

-- Sandbox clone step (ordinals 2500-2999 belong to tax).
create or replace function clone_tax_tax_code(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    insert into tax.tax_code (id, tenant_id, country_pack, code, name_en, name_ar, rate_bp, kind, effective_from,
                              effective_to, source, last_verified, verify_note, version, created_at)
    select remap_id(t.id, target), target, t.country_pack, t.code, t.name_en, t.name_ar, t.rate_bp, t.kind,
           t.effective_from, t.effective_to, t.source, t.last_verified, t.verify_note, t.version, t.created_at
    from tax.tax_code t
    where t.tenant_id = seed;
end
$fn$;
revoke execute on function clone_tax_tax_code(uuid, uuid) from public;

insert into tenant_clone_step (ordinal, module, clone_fn)
values (2500, 'tax', 'clone_tax_tax_code');
