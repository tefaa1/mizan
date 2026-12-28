-- V101: payables guards (docs/spec/r2a.md 2.4, 7.1-7.3). State machines raise MZ010; frozen columns MZ008; totals
-- MZ011; over-allocation MZ009; inactive payee account MZ012; a releaser who decided the run MZ004.

create function payables.fn_bill_state_guard() returns trigger
    language plpgsql
    security invoker
    set search_path = payables, public, pg_temp
as
$fn$
begin
    if new.state is distinct from old.state and not (
        (old.state = 'DRAFT' and new.state in ('SUBMITTED', 'VOIDED'))
            or (old.state = 'SUBMITTED' and new.state in ('MANAGER_APPROVED', 'APPROVED', 'RETURNED_FOR_INFO',
                                                          'REJECTED'))
            or (old.state = 'MANAGER_APPROVED' and new.state in ('APPROVED', 'RETURNED_FOR_INFO', 'REJECTED'))
            or (old.state = 'RETURNED_FOR_INFO' and new.state in ('DRAFT', 'VOIDED'))
            or (old.state = 'REJECTED' and new.state in ('DRAFT', 'VOIDED'))
            or (old.state = 'APPROVED' and new.state in ('SCHEDULED', 'PARTIALLY_PAID', 'PAID', 'VOIDED'))
            or (old.state = 'SCHEDULED' and new.state in ('APPROVED', 'PARTIALLY_PAID', 'PAID'))
            or (old.state = 'PARTIALLY_PAID' and new.state in ('SCHEDULED', 'PAID', 'APPROVED'))
            or (old.state = 'PAID' and new.state in ('PARTIALLY_PAID', 'SCHEDULED', 'APPROVED'))) then
        raise exception 'bill % cannot move from % to %', old.id, old.state, new.state
            using errcode = 'MZ010',
                detail = json_build_object('subjectType', 'BILL', 'from', old.state, 'to', new.state)::text;
    end if;
    if new.state = 'VOIDED' and old.state <> 'VOIDED' and old.allocated_minor <> 0 then
        raise exception 'bill % has allocated payments', old.id
            using errcode = 'MZ010',
                detail = json_build_object('subjectType', 'BILL', 'from', old.state, 'to', new.state)::text;
    end if;
    return new;
end
$fn$;
create trigger bill_state_guard
    before update of state on payables.bill
    for each row
execute function payables.fn_bill_state_guard();

-- Numbers never change; from SUBMITTED on the party, currency and money columns are frozen.
create function payables.fn_bill_immutable_guard() returns trigger
    language plpgsql
    security invoker
    set search_path = payables, public, pg_temp
as
$fn$
begin
    if (new.number, new.kind, new.entity_id, new.tenant_id) is distinct from (old.number, old.kind, old.entity_id,
                                                                              old.tenant_id)
        or (old.state not in ('DRAFT', 'RETURNED_FOR_INFO', 'REJECTED')
            and (new.party_id, new.currency, new.net_minor, new.vat_minor, new.rc_vat_minor, new.total_minor,
                 new.bill_date)
                is distinct from (old.party_id, old.currency, old.net_minor, old.vat_minor, old.rc_vat_minor,
                                  old.total_minor, old.bill_date)) then
        raise exception 'bill % is frozen', old.id
            using errcode = 'MZ008', detail = json_build_object('table', 'payables.bill', 'id', old.id)::text;
    end if;
    return new;
end
$fn$;
create trigger bill_immutable_guard
    before update on payables.bill
    for each row
execute function payables.fn_bill_immutable_guard();

-- Lines change while the bill is editable, or in the transaction that created the bill (claims are created SUBMITTED;
-- clones insert whole bills).
create function payables.fn_bill_line_guard() returns trigger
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
    if b.state not in ('DRAFT', 'RETURNED_FOR_INFO', 'REJECTED') and not b.fresh then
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
create trigger bill_line_guard
    before insert or update or delete on payables.bill_line
    for each row
execute function payables.fn_bill_line_guard();

-- A bill's party moves to its lines (bill_line_party_sync).
create function payables.fn_bill_line_party_sync() returns trigger
    language plpgsql
    security invoker
    set search_path = payables, public, pg_temp
as
$fn$
begin
    update payables.bill_line l set party_id = new.party_id where l.bill_id = new.id;
    return null;
end
$fn$;
create trigger bill_line_party_sync
    after update of party_id on payables.bill
    for each row
    when (new.party_id is distinct from old.party_id)
execute function payables.fn_bill_line_party_sync();

-- Header = sum of lines from SUBMITTED on (deferred; SECURITY DEFINER because deferred checks run as the committing
-- session user, as V61 explains).
create function payables.fn_bill_totals_guard() returns trigger
    language plpgsql
    security definer
    set search_path = payables, public, pg_temp
as
$fn$
declare
    b record;
    s record;
begin
    select x.id, x.state, x.net_minor, x.vat_minor, x.rc_vat_minor into b
    from payables.bill x
    where x.id = case when tg_table_name = 'bill' then new.id else coalesce(new.bill_id, old.bill_id) end;
    if b.id is null or b.state in ('DRAFT', 'RETURNED_FOR_INFO', 'REJECTED', 'VOIDED') then
        return null;
    end if;
    select coalesce(sum(l.net_minor), 0) as net, coalesce(sum(l.vat_minor), 0) as vat,
           coalesce(sum(l.rc_vat_minor), 0) as rc into s
    from payables.bill_line l
    where l.bill_id = b.id;
    if (s.net, s.vat, s.rc) is distinct from (b.net_minor, b.vat_minor, b.rc_vat_minor) then
        raise exception 'bill % header differs from its lines', b.id
            using errcode = 'MZ011', detail = json_build_object('documentId', b.id)::text;
    end if;
    return null;
end
$fn$;
revoke execute on function payables.fn_bill_totals_guard() from public;
create constraint trigger bill_totals_guard
    after insert or update on payables.bill
    deferrable initially deferred
    for each row
execute function payables.fn_bill_totals_guard();
create constraint trigger bill_line_totals_guard
    after insert or update or delete on payables.bill_line
    deferrable initially deferred
    for each row
execute function payables.fn_bill_totals_guard();

create function payables.fn_payment_state_guard() returns trigger
    language plpgsql
    security invoker
    set search_path = payables, public, pg_temp
as
$fn$
begin
    if new.state is distinct from old.state and not (
        (old.state = 'REQUESTED' and new.state in ('APPROVED', 'CANCELLED'))
            or (old.state = 'APPROVED' and new.state in ('SCHEDULED', 'CLEARED'))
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
create trigger payment_state_guard
    before update of state, number on payables.payment
    for each row
execute function payables.fn_payment_state_guard();

-- Shape and sums of payment.allocations (MZ011).
create function payables.fn_payment_allocations_check() returns trigger
    language plpgsql
    security invoker
    set search_path = payables, public, pg_temp
as
$fn$
declare
    e      jsonb;
    keys   text[] := '{}';
    s_amt  bigint := 0;
    s_disc bigint := 0;
    s_wht  bigint := 0;
begin
    for e in select x from jsonb_array_elements(new.allocations) x
        loop
            if jsonb_typeof(e) <> 'object'
                or jsonb_typeof(e -> 'openItemKey') is distinct from 'string'
                or jsonb_typeof(e -> 'accountKey') is distinct from 'string'
                or jsonb_typeof(e -> 'amountMinor') is distinct from 'number'
                or (e ->> 'amountMinor')::bigint = 0
                or (e ? 'billId' and jsonb_typeof(e -> 'billId') not in ('string', 'null'))
                or (e ->> 'openItemKey') = any (keys)
                or (coalesce((e ->> 'whtMinor')::bigint, 0) <> 0 and (e ->> 'amountMinor')::bigint < 0) then
                raise exception 'invalid allocation on payment %', new.id
                    using errcode = 'MZ011', detail = json_build_object('documentId', new.id)::text;
            end if;
            keys := keys || (e ->> 'openItemKey');
            s_amt := s_amt + (e ->> 'amountMinor')::bigint;
            s_disc := s_disc + coalesce((e ->> 'discountMinor')::bigint, 0);
            s_wht := s_wht + coalesce((e ->> 'whtMinor')::bigint, 0);
        end loop;
    if jsonb_array_length(new.allocations) > 0
        and (s_amt <> new.gross_minor or s_disc <> new.discount_minor or s_wht <> new.wht_minor) then
        raise exception 'allocations of payment % do not sum to its totals', new.id
            using errcode = 'MZ011', detail = json_build_object('documentId', new.id)::text;
    end if;
    return new;
end
$fn$;
create trigger payment_allocations_check
    before insert or update of allocations, state on payables.payment
    for each row
execute function payables.fn_payment_allocations_check();

-- Recompute allocated_minor and cleared_minor of every bill a payment names (old and new), locked in id order (MZ009).
create function payables.fn_payment_bill_totals() returns trigger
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
            from (select coalesce(sum(abs((a ->> 'amountMinor')::bigint) + coalesce((a ->> 'discountMinor')::bigint, 0))
                                  filter (where p.state in ('SCHEDULED', 'SENT', 'PRESENTED', 'CLEARED')), 0) as allocated,
                         coalesce(sum(abs((a ->> 'amountMinor')::bigint) + coalesce((a ->> 'discountMinor')::bigint, 0))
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
create trigger payment_bill_totals
    after insert or update of allocations, state or delete on payables.payment
    for each row
execute function payables.fn_payment_bill_totals();

create function payables.fn_payment_run_state_guard() returns trigger
    language plpgsql
    security invoker
    set search_path = payables, public, pg_temp
as
$fn$
begin
    if new.state is distinct from old.state and not (
        (old.state = 'DRAFT' and new.state in ('PROPOSED', 'CANCELLED'))
            or (old.state = 'PROPOSED' and new.state in ('APPROVED', 'DRAFT', 'CANCELLED'))
            or (old.state = 'APPROVED' and new.state in ('FILE_GENERATED', 'CANCELLED'))
            or (old.state = 'FILE_GENERATED' and new.state in ('RELEASED', 'CANCELLED'))
            or (old.state = 'RELEASED' and new.state in ('CONFIRMED', 'PARTIALLY_FAILED'))
            or (old.state in ('CONFIRMED', 'PARTIALLY_FAILED') and new.state = 'RELEASED')) then
        raise exception 'payment run % cannot move from % to %', old.id, old.state, new.state
            using errcode = 'MZ010',
                detail = json_build_object('subjectType', 'PAYMENT_RUN', 'from', old.state, 'to', new.state)::text;
    end if;
    if new.number is distinct from old.number then
        raise exception 'payment run % keeps its number', old.id
            using errcode = 'MZ008', detail = json_build_object('table', 'payables.payment_run', 'id', old.id)::text;
    end if;
    return new;
end
$fn$;
create trigger payment_run_state_guard
    before update of state, number on payables.payment_run
    for each row
execute function payables.fn_payment_run_state_guard();

-- The releaser decided no level of the run's approval (MZ004 releaser_approved_run).
create function payables.fn_payment_run_release_guard() returns trigger
    language plpgsql
    security invoker
    set search_path = payables, public, pg_temp
as
$fn$
begin
    if new.released_by is not null and exists (select 1
                                               from public.v_approval_decision d
                                               where d.request_id = new.approval_request_id
                                                 and d.decided_by = new.released_by) then
        raise exception 'the releaser of run % approved it', new.id
            using errcode = 'MZ004', detail = json_build_object('rule', 'releaser_approved_run')::text;
    end if;
    return new;
end
$fn$;
create trigger payment_run_release_guard
    before update of released_by on payables.payment_run
    for each row
execute function payables.fn_payment_run_release_guard();
