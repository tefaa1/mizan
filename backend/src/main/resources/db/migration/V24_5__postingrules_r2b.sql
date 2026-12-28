-- V24_5: posting ruleset simulation columns and the effective-date guard (docs/spec/r2b.md 11.2, 7.5).

alter table posting.posting_ruleset
    add column simulated_definition_sha256 text        null,
    add column simulated_period_id         uuid        null,
    add column simulated_at                timestamptz null,
    add column simulated_by                uuid        null references app_user (id),
    add column proposal_reason             text        null,
    add constraint posting_ruleset_simulated_check
        check ((simulated_definition_sha256 is null) = (simulated_at is null)),
    add constraint posting_ruleset_reason_check
        check (proposal_reason is null or length(btrim(proposal_reason)) between 5 and 500);
grant update (simulated_definition_sha256, simulated_period_id, simulated_at, simulated_by, proposal_reason)
    on posting.posting_ruleset to mizan_app;

-- MZ023 on a move to PROPOSED whose effective_from is retroactive (on or before the end of the entity's latest
-- SOFT_CLOSED, CLOSED or REOPENED period) or overlaps the ACTIVE version (on or before its effective_from);
-- MZ008 when the definition of a CUSTOM ruleset outside DRAFT and SIMULATED changes (SYSTEM rulesets are reinstalled
-- from resources by the LED lane's installer).
create or replace function posting.fn_posting_ruleset_guard() returns trigger
    language plpgsql
    security invoker
    set search_path = posting, ledger, public, pg_temp
as
$fn$
declare
    closed_end   date;
    active_from  date;
begin
    if new.definition is distinct from old.definition and old.kind = 'CUSTOM'
        and old.state not in ('DRAFT', 'SIMULATED') then
        raise exception 'ruleset % is % and its definition is frozen', old.id, old.state
            using errcode = 'MZ008',
                detail = json_build_object('rulesetId', old.id, 'rule', 'definition_frozen')::text;
    end if;
    if new.state = 'PROPOSED' and old.state is distinct from 'PROPOSED' then
        select max(fp.end_date) into closed_end
        from ledger.fiscal_period fp
        where fp.entity_id = new.entity_id
          and fp.status in ('SOFT_CLOSED', 'CLOSED', 'REOPENED');
        if closed_end is not null and new.effective_from <= closed_end then
            raise exception 'ruleset % would apply retroactively', new.id
                using errcode = 'MZ023', detail = json_build_object('rulesetId', new.id, 'rule', 'retroactive')::text;
        end if;
        select max(r.effective_from) into active_from
        from posting.posting_ruleset r
        where r.entity_id = new.entity_id
          and r.purpose = new.purpose
          and r.state = 'ACTIVE'
          and r.id <> new.id;
        if active_from is not null and new.effective_from <= active_from then
            raise exception 'ruleset % overlaps the active version', new.id
                using errcode = 'MZ023', detail = json_build_object('rulesetId', new.id, 'rule', 'overlap')::text;
        end if;
    end if;
    return new;
end
$fn$;

create trigger posting_ruleset_guard
    before update on posting.posting_ruleset
    for each row
execute function posting.fn_posting_ruleset_guard();

create or replace view posting.v_posting_ruleset with (security_invoker = true) as
select r.tenant_id,
       r.entity_id,
       r.id,
       r.code,
       r.version_no,
       r.name_en,
       r.name_ar,
       r.country_pack,
       r.kind,
       r.purpose,
       r.state,
       r.effective_from,
       r.effective_to,
       r.definition_sha256,
       r.based_on_id,
       r.created_at,
       r.definition,
       r.simulated_definition_sha256,
       r.simulated_period_id,
       r.simulated_at,
       r.simulated_by,
       r.proposal_reason
from posting.posting_ruleset r;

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
                                         created_at, simulated_definition_sha256, simulated_period_id, simulated_at,
                                         simulated_by, proposal_reason)
    select remap_id(r.id, target), target, remap_id(r.entity_id, target), r.code, r.version_no, r.name_en, r.name_ar,
           r.country_pack, r.kind, r.purpose, r.state, r.effective_from, r.effective_to, r.definition,
           r.definition_sha256, remap_id(r.based_on_id, target), r.simulation, remap_id(r.proposed_by, target),
           r.proposed_at, remap_id(r.approved_by, target), r.approved_at, remap_id(r.approval_request_id, target),
           remap_id(r.created_by, target), r.version, r.created_at, r.simulated_definition_sha256,
           remap_id(r.simulated_period_id, target), r.simulated_at, remap_id(r.simulated_by, target),
           r.proposal_reason
    from posting.posting_ruleset r
    where r.tenant_id = seed;
end
$fn$;
