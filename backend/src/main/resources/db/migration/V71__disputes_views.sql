-- V71: the disputes SQL contract (SPEC 4.4). Other modules (reporting, seed) read disputes only through these views.
-- Every view is security_invoker, so the reader's tenant and entity policies apply to the base tables (lanes rule 10).
-- Column lists start with tenant_id, entity_id and the SPEC 4.4 columns in SPEC order; columns after them are additions.
-- Columns may be added later, never renamed or dropped within a release.

create view disputes.v_exception with (security_invoker = true) as
select e.tenant_id,
       e.entity_id,
       e.id,
       e.type,
       e.state,
       e.provider_party_id,
       e.shipment_id,
       e.awb,
       e.statement_id,
       e.evidence_key,
       e.exposure_minor,
       e.claimable_minor,
       e.recovered_minor,
       e.written_off_minor,
       e.currency,
       e.trigger_date,
       e.deadline_date,
       l.claim_id,
       -- additions beyond SPEC 4.4
       e.component,
       e.fee_type,
       e.exposure_vat_minor,
       e.exposure_minor - e.recovered_minor - e.written_off_minor as residual_minor,
       e.calendar_id,
       e.claim_window_bd,
       e.raised_on,
       e.dismissed_on,
       e.expired_on,
       e.recovered_on,
       e.written_off_on,
       e.write_off_requested_minor,
       e.write_off_approval_id
from disputes.exception_item e
left join disputes.claim_line l on l.exception_id = e.id and l.released is null;

comment on view disputes.v_exception is
    'Exceptions (SPEC 4.4). claim_id: the claim currently holding the exception (null when none). residual_minor: '
    'exposure not yet recovered or written off.';

create view disputes.v_claim with (security_invoker = true) as
select c.tenant_id,
       c.entity_id,
       c.id,
       c.number,
       c.provider_party_id,
       c.state,
       c.period_start,
       c.period_end,
       c.submitted_on,
       c.acknowledged_on,
       coalesce(l.claimed_minor, 0)   as claimable_minor,
       coalesce(l.accepted_minor, 0)  as accepted_minor,
       coalesce(r.recovered_minor, 0) as recovered_minor,
       c.currency,
       -- additions beyond SPEC 4.4
       coalesce(l.line_count, 0)      as line_count,
       c.created_on,
       c.responded_on,
       c.escalated_on,
       c.settled_on,
       c.closed_on,
       c.withdrawn_on,
       c.response_due_on,
       c.provider_reference
from disputes.claim c
left join lateral (
    -- the lines the claim holds; a withdrawn claim reports the lines it held when it was withdrawn
    select sum(cl.claimed_minor)::bigint  as claimed_minor,
           sum(cl.accepted_minor)::bigint as accepted_minor,
           count(*)::int                  as line_count
    from disputes.claim_line cl
    where cl.claim_id = c.id
      and (cl.released is null or cl.released = 'WITHDRAWN')
    ) l on true
left join lateral (
    select sum(rc.allocated_minor)::bigint as recovered_minor
    from disputes.recovery rc
    where rc.claim_id = c.id
    ) r on true;

comment on view disputes.v_claim is
    'Claims (SPEC 4.4). claimable_minor: total claimed on the held lines; accepted_minor: total the provider accepted; '
    'recovered_minor: total allocated from the claim''s recoveries.';

create view disputes.v_recovery with (security_invoker = true) as
select r.tenant_id,
       r.entity_id,
       r.id,
       r.claim_id,
       r.kind,
       r.document_number,
       r.document_date,
       r.amount_minor,
       r.allocated_minor,
       r.recorded_on,
       -- additions beyond SPEC 4.4
       r.state,
       r.currency,
       r.provider_party_id,
       r.net_minor,
       r.vat_minor,
       r.receivable_key
from disputes.recovery r;

comment on view disputes.v_recovery is
    'Recoveries (SPEC 4.4). amount_minor - allocated_minor is unallocated. "Recovered this month" = sum of '
    'v_recovery_allocation.amount_minor by allocated_on.';

-- Additional views (not in SPEC 4.4): line decisions and allocations, for reporting (leakage report, recovered this
-- month) and ledger tie-outs.
create view disputes.v_claim_line with (security_invoker = true) as
select cl.tenant_id,
       cl.entity_id,
       cl.id,
       cl.claim_id,
       cl.exception_id,
       cl.line_no,
       cl.released,
       cl.claimed_minor,
       cl.decision,
       cl.accepted_minor,
       cl.reason_code,
       cl.decided_on,
       cl.rejection_accepted_on
from disputes.claim_line cl;

comment on view disputes.v_claim_line is
    'Claim lines: amount claimed, the provider''s decision and the acceptance of a rejection. released is null while '
    'the line holds its exception.';

create view disputes.v_recovery_allocation with (security_invoker = true) as
select a.tenant_id,
       a.entity_id,
       a.id,
       a.recovery_id,
       a.claim_id,
       a.exception_id,
       a.amount_minor,
       a.vat_minor,
       a.allocated_on
from disputes.recovery_allocation a;

comment on view disputes.v_recovery_allocation is 'Recovery allocations, one per (recovery, exception).';

-- Views are read-only for the app role (the schema's default privileges also granted INSERT and UPDATE).
revoke insert, update on disputes.v_exception, disputes.v_claim, disputes.v_recovery, disputes.v_claim_line,
    disputes.v_recovery_allocation from mizan_app;
