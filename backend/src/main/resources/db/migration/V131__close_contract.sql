-- V131: close read contract (docs/spec/r2b.md 3.3).

create view close.v_close_task with (security_invoker = true) as
select t.tenant_id, t.entity_id, t.id, t.period_id, t.period_code, t.task_key, t.kind, t.check_key, t.procedure,
       t.name_en, t.name_ar, t.ordinal, t.required, t.severity, t.due_on, t.owner_role, t.state, t.last_check_status,
       t.last_check_violations, t.last_check_evidence, t.last_checked_at, t.last_checked_by, t.data,
       t.waiver_approval_id, t.waiver_reason, t.blocked_reason, t.note, t.completed_by, t.completed_at, t.version,
       t.created_at
from close.close_task t;

create view close.v_recurring_journal with (security_invoker = true) as
select r.tenant_id, r.entity_id, r.id, r.code, r.revision, r.name_en, r.name_ar, r.kind, r.currency, r.day_of_period,
       r.auto_reverse, r.lines, r.total_minor, r.effective_from, r.effective_to, r.state, r.supersedes_id,
       r.created_by, r.activated_by, r.activated_at, r.retired_by, r.retired_at, r.version, r.created_at
from close.recurring_journal r;

create view close.v_late_posting with (security_invoker = true) as
select j.tenant_id,
       j.entity_id,
       j.id                    as journal_id,
       j.number,
       j.document_date,
       j.original_period_id,
       j.original_period_code,
       j.period_id,
       j.period_code,
       j.kind                  as journal_kind,
       j.source_module,
       j.source_type,
       j.source_id,
       j.business_event_id,
       j.description,
       coalesce((select sum(p.functional_amount_minor)
                 from ledger.v_posting p
                 where p.journal_id = j.id
                   and p.functional_amount_minor > 0), 0)::bigint as amount_minor,
       j.created_at
from ledger.v_journal j
where j.late;

-- Views are read-only for the application (schema default privileges would grant writes on new views).
do $views$
declare
    v text;
begin
    for v in select format('%I.%I', schemaname, viewname) from pg_views where schemaname = 'close'
        loop
            execute format('revoke insert, update, delete, truncate on %s from mizan_app', v);
        end loop;
end
$views$;
