-- V79_7_1: OPS lane, r2c 2.9. clone_disputes_recovery copies recovery.posted_by (same name, same tenant_clone_step
-- row).
create or replace function clone_disputes_recovery(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    insert into disputes.recovery (id, tenant_id, entity_id, claim_id, provider_party_id, kind, state,
                                   document_number, document_date, currency, net_minor, vat_minor, amount_minor,
                                   allocated_minor, receivable_key, statement_id, statement_line_id,
                                   attachment_document_id, proposed_allocations, approval_request_id, recorded_on,
                                   recorded_by, note, version, created_at, updated_at, posted_by)
    select remap_id(r.id, target),
           target,
           remap_id(r.entity_id, target),
           remap_id(r.claim_id, target),
           remap_id(r.provider_party_id, target),
           r.kind,
           r.state,
           r.document_number,
           r.document_date,
           r.currency,
           r.net_minor,
           r.vat_minor,
           r.amount_minor,
           0,
           r.receivable_key,
           remap_id(r.statement_id, target),
           remap_id(r.statement_line_id, target),
           remap_id(r.attachment_document_id, target),
           -- the proposal names exceptions: remap them, the approval handler applies it to the sandbox's rows
           case
               when r.proposed_allocations is null then null
               else (select coalesce(jsonb_agg(
                                         case
                                             when a.item ? 'exceptionId' then
                                                 jsonb_set(a.item, '{exceptionId}',
                                                           to_jsonb(remap_id((a.item ->> 'exceptionId')::uuid,
                                                                             target)::text))
                                             else a.item
                                             end
                                         order by a.n), '[]'::jsonb)
                     from jsonb_array_elements(r.proposed_allocations) with ordinality a(item, n))
               end,
           remap_id(r.approval_request_id, target),
           r.recorded_on,
           remap_id(r.recorded_by, target),
           r.note,
           r.version,
           r.created_at,
           r.updated_at,
           r.posted_by
    from disputes.recovery r
    where r.tenant_id = seed;
end
$fn$;
