-- V72: sandbox clone steps of disputes (ordinals 7000-7999, docs/spec/platform.md). platform_clone_tenant() runs them
-- as the owner, in ordinal order, after the platform steps (legal_entity, party, app_user, approval_request, document).
-- Every id and every reference is remapped with remap_id(), including ids of other modules' rows (shipments,
-- statements, statement lines, contracts), which those modules remap the same way. Evidence JSON is copied verbatim.
--
-- The running totals exception_item.recovered_minor and recovery.allocated_minor are copied as 0: step 7400 inserts the
-- allocations and the trigger recovery_allocation_apply adds them up again, to exactly the seed's totals.

create or replace function clone_disputes_exception_item(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    insert into disputes.exception_item (id, tenant_id, entity_id, type, state, evidence_key, provider_party_id,
                                         shipment_id, awb, statement_id, statement_line_ids, component, fee_type,
                                         currency, exposure_minor, exposure_vat_minor, claimable_minor,
                                         recovered_minor, written_off_minor, liability_rule, contract_id,
                                         contract_version, calendar_id, claim_window_bd, trigger_date, deadline_date,
                                         raised_on, evidence, dismissal_reason, dismissed_by, dismissed_on,
                                         expired_on, recovered_on, write_off_prior_state, write_off_requested_minor,
                                         write_off_reason, write_off_requested_by, write_off_requested_on,
                                         write_off_approval_id, written_off_on, version, created_at, updated_at)
    select remap_id(e.id, target),
           target,
           remap_id(e.entity_id, target),
           e.type,
           e.state,
           e.evidence_key,
           remap_id(e.provider_party_id, target),
           remap_id(e.shipment_id, target),
           e.awb,
           remap_id(e.statement_id, target),
           array(select remap_id(s.line_id, target)
                 from unnest(e.statement_line_ids) with ordinality s(line_id, n)
                 order by s.n),
           e.component,
           e.fee_type,
           e.currency,
           e.exposure_minor,
           e.exposure_vat_minor,
           e.claimable_minor,
           0,
           e.written_off_minor,
           e.liability_rule,
           remap_id(e.contract_id, target),
           e.contract_version,
           remap_id(e.calendar_id, target),
           e.claim_window_bd,
           e.trigger_date,
           e.deadline_date,
           e.raised_on,
           e.evidence,
           e.dismissal_reason,
           remap_id(e.dismissed_by, target),
           e.dismissed_on,
           e.expired_on,
           e.recovered_on,
           e.write_off_prior_state,
           e.write_off_requested_minor,
           e.write_off_reason,
           remap_id(e.write_off_requested_by, target),
           e.write_off_requested_on,
           remap_id(e.write_off_approval_id, target),
           e.written_off_on,
           e.version,
           e.created_at,
           e.updated_at
    from disputes.exception_item e
    where e.tenant_id = seed;
end
$fn$;

create or replace function clone_disputes_claim(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    insert into disputes.claim (id, tenant_id, entity_id, number, number_year, number_seq, provider_party_id, state,
                                currency, period_start, period_end, created_on, submitted_on, acknowledged_on,
                                responded_on, escalated_on, settled_on, closed_on, withdrawn_on, response_time_bd,
                                response_due_on, provider_reference, digits, recipient_email,
                                evidence_pack_document_id, evidence_csv_document_id, email_document_id, note,
                                withdrawal_reason, created_by, version, created_at, updated_at)
    select remap_id(c.id, target),
           target,
           remap_id(c.entity_id, target),
           c.number,
           c.number_year,
           c.number_seq,
           remap_id(c.provider_party_id, target),
           c.state,
           c.currency,
           c.period_start,
           c.period_end,
           c.created_on,
           c.submitted_on,
           c.acknowledged_on,
           c.responded_on,
           c.escalated_on,
           c.settled_on,
           c.closed_on,
           c.withdrawn_on,
           c.response_time_bd,
           c.response_due_on,
           c.provider_reference,
           c.digits,
           c.recipient_email,
           remap_id(c.evidence_pack_document_id, target),
           remap_id(c.evidence_csv_document_id, target),
           remap_id(c.email_document_id, target),
           c.note,
           c.withdrawal_reason,
           remap_id(c.created_by, target),
           c.version,
           c.created_at,
           c.updated_at
    from disputes.claim c
    where c.tenant_id = seed;
end
$fn$;

create or replace function clone_disputes_claim_line(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    insert into disputes.claim_line (id, tenant_id, entity_id, claim_id, exception_id, line_no, released, released_on,
                                     claimed_minor, decision, accepted_minor, reason_code, decided_on,
                                     decision_source, response_statement_id, response_line_id, rejection_accepted_by,
                                     rejection_accepted_on, rejection_note, created_at, updated_at)
    select remap_id(l.id, target),
           target,
           remap_id(l.entity_id, target),
           remap_id(l.claim_id, target),
           remap_id(l.exception_id, target),
           l.line_no,
           l.released,
           l.released_on,
           l.claimed_minor,
           l.decision,
           l.accepted_minor,
           l.reason_code,
           l.decided_on,
           l.decision_source,
           remap_id(l.response_statement_id, target),
           remap_id(l.response_line_id, target),
           remap_id(l.rejection_accepted_by, target),
           l.rejection_accepted_on,
           l.rejection_note,
           l.created_at,
           l.updated_at
    from disputes.claim_line l
    where l.tenant_id = seed;
end
$fn$;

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
                                   recorded_by, note, version, created_at, updated_at)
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
           r.updated_at
    from disputes.recovery r
    where r.tenant_id = seed;
end
$fn$;

create or replace function clone_disputes_recovery_allocation(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    -- inserted in exception order, like the application, so the trigger takes its row locks in a stable order
    insert into disputes.recovery_allocation (id, tenant_id, entity_id, recovery_id, claim_id, exception_id,
                                              amount_minor, vat_minor, allocated_on, allocated_by, created_at)
    select remap_id(a.id, target),
           target,
           remap_id(a.entity_id, target),
           remap_id(a.recovery_id, target),
           remap_id(a.claim_id, target),
           remap_id(a.exception_id, target),
           a.amount_minor,
           a.vat_minor,
           a.allocated_on,
           remap_id(a.allocated_by, target),
           a.created_at
    from disputes.recovery_allocation a
    where a.tenant_id = seed
    order by a.exception_id, a.created_at, a.id;
end
$fn$;

revoke execute on function clone_disputes_exception_item(uuid, uuid) from public;
revoke execute on function clone_disputes_claim(uuid, uuid) from public;
revoke execute on function clone_disputes_claim_line(uuid, uuid) from public;
revoke execute on function clone_disputes_recovery(uuid, uuid) from public;
revoke execute on function clone_disputes_recovery_allocation(uuid, uuid) from public;

-- Foreign-key order: exceptions and claims, then the lines that join them, then recoveries and their allocations.
insert into tenant_clone_step (ordinal, module, clone_fn)
values (7000, 'disputes', 'clone_disputes_exception_item'),
       (7100, 'disputes', 'clone_disputes_claim'),
       (7200, 'disputes', 'clone_disputes_claim_line'),
       (7300, 'disputes', 'clone_disputes_recovery'),
       (7400, 'disputes', 'clone_disputes_recovery_allocation');
