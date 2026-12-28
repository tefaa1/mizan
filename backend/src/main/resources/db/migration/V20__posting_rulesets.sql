-- V20: posting rules module (lane A) - schema posting, the versioned rulesets, their view and clone step.
-- Design: docs/spec/ledger.md section 9. Behaviour: PRODUCT.md 3 (module 2), 8.5; contract: SPEC 5.2.

create schema posting;
comment on schema posting is 'Posting rules module: versioned, effective-dated rulesets that turn business events into journals.';

grant usage on schema posting to mizan_app;
alter default privileges in schema posting grant select on tables to mizan_app;

create table posting.posting_ruleset
(
    id                  uuid primary key,
    tenant_id           uuid        not null references tenant (id) on delete cascade,
    entity_id           uuid        not null references legal_entity (id),
    code                text        not null,         -- 'EG-SYSTEM', 'OPENING' (system rulesets) or a custom code
    version_no          int         not null,         -- 1.. per (entity, code); a new version is a new row
    name_en             text        not null,
    name_ar             text        not null,
    country_pack        text        not null,         -- 'EG', 'KSA'
    kind                text        not null,         -- SYSTEM (seeded, read-only) or CUSTOM (R2b editor)
    purpose             text        not null,         -- STANDARD (business events) or OPENING (the go-live journal only)
    state               text        not null default 'DRAFT', -- DRAFT, SIMULATED, PROPOSED, ACTIVE, SUPERSEDED, REJECTED
    effective_from      date,                         -- first document date the version applies to (set on activation)
    effective_to        date,                         -- last document date (set when superseded); null = open-ended
    definition          jsonb       not null,         -- the ruleset document (docs/spec/ledger.md 9.2), parsed into the sealed AST
    definition_sha256   text        not null,         -- hex SHA-256 of the canonical definition (simulation and repost keys)
    based_on_id         uuid,                         -- the version this one was copied from
    simulation          jsonb,                        -- R2b: summary of the last simulation (trial-balance diff)
    proposed_by         uuid references app_user (id),
    proposed_at         timestamptz,
    approved_by         uuid references app_user (id), -- the owner who approved the activation (R2b)
    approved_at         timestamptz,
    approval_request_id uuid,                         -- platform approval_request of the activation (R2b)
    created_by          uuid references app_user (id),
    version             int         not null default 0, -- optimistic concurrency of the row (If-Match), not the ruleset version
    created_at          timestamptz not null,         -- wall-clock time, set by the service (AppClock.instant())
    constraint posting_ruleset_entity_code_version_key unique (entity_id, code, version_no),
    constraint posting_ruleset_id_entity_key unique (id, entity_id),
    constraint posting_ruleset_based_on_fkey foreign key (based_on_id, entity_id)
        references posting.posting_ruleset (id, entity_id),
    constraint posting_ruleset_code_check check (code ~ '^[A-Z][A-Z0-9-]{1,39}$'),
    constraint posting_ruleset_version_no_check check (version_no >= 1),
    constraint posting_ruleset_kind_check check (kind in ('SYSTEM', 'CUSTOM')),
    constraint posting_ruleset_purpose_check check (purpose in ('STANDARD', 'OPENING')),
    constraint posting_ruleset_state_check check (state in ('DRAFT', 'SIMULATED', 'PROPOSED', 'ACTIVE', 'SUPERSEDED',
                                                            'REJECTED')),
    constraint posting_ruleset_effective_check check (
        (state in ('ACTIVE', 'SUPERSEDED')) = (effective_from is not null)
            and (effective_to is null or effective_to >= effective_from)
            and (state = 'SUPERSEDED' or effective_to is null)),
    constraint posting_ruleset_definition_check check (jsonb_typeof(definition) = 'object'),
    constraint posting_ruleset_sha_check check (definition_sha256 ~ '^[0-9a-f]{64}$'),
    constraint posting_ruleset_opening_check check (purpose <> 'OPENING' or kind = 'SYSTEM')
);
comment on table posting.posting_ruleset is
    'Versioned posting rulesets per entity. Exactly one ACTIVE version per entity and purpose; effective ranges of ACTIVE and SUPERSEDED versions never overlap (service-checked). SYSTEM rulesets (EG-SYSTEM, OPENING) are seeded ACTIVE and read-only.';
create unique index posting_ruleset_one_active_idx on posting.posting_ruleset (entity_id, purpose) where state = 'ACTIVE';
create index posting_ruleset_lookup_idx on posting.posting_ruleset (entity_id, purpose, effective_from);

select platform_enable_rls('posting.posting_ruleset');
select platform_enable_entity_rls('posting.posting_ruleset');

grant select, insert on posting.posting_ruleset to mizan_app;
-- the definition columns are writable for DRAFT custom rulesets only (guard trigger in the build phase, MZ008)
grant update (name_en, name_ar, state, effective_from, effective_to, definition, definition_sha256, simulation,
              proposed_by, proposed_at, approved_by, approved_at, approval_request_id, version)
    on posting.posting_ruleset to mizan_app;

-- The ruleset contract other modules (and the ledger's journal screen) read.
create view posting.v_posting_ruleset with (security_invoker = true) as
select r.tenant_id,
       r.entity_id,
       r.id,
       r.code,
       r.version_no,
       r.name_en,
       r.name_ar,
       r.country_pack,
       r.kind,              -- SYSTEM, CUSTOM
       r.purpose,           -- STANDARD, OPENING
       r.state,             -- DRAFT, SIMULATED, PROPOSED, ACTIVE, SUPERSEDED, REJECTED
       r.effective_from,
       r.effective_to,
       r.definition_sha256,
       r.based_on_id,
       r.created_at,
       r.definition
from posting.posting_ruleset r;
comment on view posting.v_posting_ruleset is 'Posting rulesets with their definition (read-only contract).';

-- Sandbox clone step (ordinals 2000-2499 belong to postingrules).
create or replace function clone_postingrules_posting_ruleset(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    insert into posting.posting_ruleset (id, tenant_id, entity_id, code, version_no, name_en, name_ar, country_pack,
                                         kind, purpose, state, effective_from, effective_to, definition,
                                         definition_sha256, based_on_id, simulation, proposed_by, proposed_at,
                                         approved_by, approved_at, approval_request_id, created_by, version,
                                         created_at)
    select remap_id(r.id, target), target, remap_id(r.entity_id, target), r.code, r.version_no, r.name_en, r.name_ar,
           r.country_pack, r.kind, r.purpose, r.state, r.effective_from, r.effective_to, r.definition,
           r.definition_sha256, remap_id(r.based_on_id, target), r.simulation, remap_id(r.proposed_by, target),
           r.proposed_at, remap_id(r.approved_by, target), r.approved_at, remap_id(r.approval_request_id, target),
           remap_id(r.created_by, target), r.version, r.created_at
    from posting.posting_ruleset r
    where r.tenant_id = seed;
end
$fn$;
revoke execute on function clone_postingrules_posting_ruleset(uuid, uuid) from public;

insert into tenant_clone_step (ordinal, module, clone_fn)
values (2000, 'postingrules', 'clone_postingrules_posting_ruleset');
