-- V105: payables fixes of the R2 review (docs/spec/r2-review-findings.md).
--   M12  evidence that arrives or lapses while a bill is SUBMITTED moves its lines between RECOVERABLE and
--        PENDING_EVIDENCE, so approval posts the VAT where the evidence says
--   M13  an APPROVED payment outside a run may be cancelled
--   M4   an allocation's amountMinor is gross of its early-payment discount: the discount is not added again

create or replace function payables.fn_bill_line_guard() returns trigger
    language plpgsql
    security invoker
    set search_path = payables, public, pg_temp
as
$fn$
declare
    b record;
begin
    if tg_op = 'DELETE' and pg_trigger_depth() > 1 then
        return old; -- the cascade of a deleted sandbox tenant
    end if;
    select x.state, x.party_id, x.xmin = pg_current_xact_id()::xid as fresh into b
    from payables.bill x
    where x.id = coalesce(new.bill_id, old.bill_id);
    if b.state not in ('DRAFT', 'RETURNED_FOR_INFO', 'REJECTED') and not b.fresh
        and not (tg_op = 'UPDATE' and b.state in ('SUBMITTED', 'MANAGER_APPROVED')
            and old.vat_treatment in ('RECOVERABLE', 'PENDING_EVIDENCE')
            and new.vat_treatment in ('RECOVERABLE', 'PENDING_EVIDENCE')
            and to_jsonb(new) - 'vat_treatment' = to_jsonb(old) - 'vat_treatment') then
        raise exception 'lines of bill % are frozen', coalesce(new.bill_id, old.bill_id)
            using errcode = 'MZ008',
                detail = json_build_object('table', 'payables.bill_line', 'id', coalesce(new.id, old.id))::text;
    end if;
    if tg_op = 'DELETE' then
        return old;
    end if;
    new.party_id := b.party_id;
    return new;
end
$fn$;

create or replace function payables.fn_payment_state_guard() returns trigger
    language plpgsql
    security invoker
    set search_path = payables, public, pg_temp
as
$fn$
begin
    if new.state is distinct from old.state and not (
        (old.state = 'REQUESTED' and new.state in ('APPROVED', 'CANCELLED'))
            or (old.state = 'APPROVED' and new.state in ('SCHEDULED', 'CLEARED', 'CANCELLED'))
            or (old.state = 'SCHEDULED' and new.state in ('APPROVED', 'CANCELLED', 'SENT'))
            or (old.state = 'SENT' and new.state in ('PRESENTED', 'CLEARED', 'FAILED', 'CANCELLED'))
            or (old.state = 'PRESENTED' and new.state in ('CLEARED', 'BOUNCED'))
            or (old.state = 'CLEARED' and new.state = 'SENT' and old.method <> 'CASH')) then
        raise exception 'payment % cannot move from % to %', old.id, old.state, new.state
            using errcode = 'MZ010',
                detail = json_build_object('subjectType', 'PAYMENT', 'from', old.state, 'to', new.state)::text;
    end if;
    if new.number is distinct from old.number then
        raise exception 'payment % keeps its number', old.id
            using errcode = 'MZ008', detail = json_build_object('table', 'payables.payment', 'id', old.id)::text;
    end if;
    -- MZ012: a transfer leaves only to an ACTIVE payee account
    if new.state = 'SENT' and old.state is distinct from 'SENT' and new.method = 'TRANSFER'
        and new.party_bank_account_id is not null
        and not exists (select 1
                        from public.v_party_bank_account a
                        where a.id = new.party_bank_account_id
                          and a.state = 'ACTIVE') then
        raise exception 'payee bank account of payment % is not active', new.id
            using errcode = 'MZ012', detail = json_build_object('partyId', new.party_id)::text;
    end if;
    return new;
end
$fn$;

create or replace function payables.fn_payment_bill_totals() returns trigger
    language plpgsql
    security invoker
    set search_path = payables, public, pg_temp
as
$fn$
declare
    bid uuid;
    b   record;
begin
    for bid in select distinct (x ->> 'billId')::uuid
               from jsonb_array_elements(
                            case when tg_op <> 'INSERT' then old.allocations else '[]'::jsonb end
                                || case when tg_op <> 'DELETE' then new.allocations else '[]'::jsonb end) x
               where x ->> 'billId' is not null
               order by 1
        loop
            perform 1 from payables.bill where id = bid for update;
            update payables.bill bl
            set allocated_minor = t.allocated,
                cleared_minor   = t.cleared
            from (select coalesce(sum(abs((a ->> 'amountMinor')::bigint))
                                  filter (where p.state in ('SCHEDULED', 'SENT', 'PRESENTED', 'CLEARED')), 0) as allocated,
                         coalesce(sum(abs((a ->> 'amountMinor')::bigint))
                                  filter (where p.state = 'CLEARED'), 0)                                      as cleared
                  from payables.payment p
                           cross join lateral jsonb_array_elements(p.allocations) a
                  where p.allocations @> jsonb_build_array(jsonb_build_object('billId', bid::text))
                    and (a ->> 'billId')::uuid = bid) t
            where bl.id = bid
            returning bl.id, bl.allocated_minor, bl.settled_externally_minor, bl.total_minor into b;
            if b.allocated_minor + b.settled_externally_minor > b.total_minor then
                raise exception 'allocations exceed the open amount of bill %', bid
                    using errcode = 'MZ009',
                        detail = json_build_object('billId', bid, 'rule', 'allocation_exceeds_open_amount')::text;
            end if;
        end loop;
    return null;
end
$fn$;
