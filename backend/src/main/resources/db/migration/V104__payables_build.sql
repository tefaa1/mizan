-- V104 (lane PAY, build phase): voucher numbers on cash payments and advance returns, bill attachments, and the
-- treasury rows the contracts phase left to PAY (payroll net pay, expected withholding on bill rows).

alter table payables.payment
    add column vouchers jsonb not null default '[]'::jsonb
        constraint payment_vouchers_check check (jsonb_typeof(vouchers) = 'array');
comment on column payables.payment.vouchers is
    'Cash vouchers: [{number (CPV-/CRV-{entity}-{yyyy}-{seq:6}), kind (PAYMENT, RECEIPT), amountMinor, on}].';

alter table payables.bill
    add column attachment_document_ids uuid[] not null default '{}';
comment on column payables.bill.attachment_document_ids is 'Documents attached by B3 or a portal upload.';
alter table payables.bill
    add column external_settlements jsonb not null default '[]'::jsonb
        constraint bill_external_settlements_check check (jsonb_typeof(external_settlements) = 'array');
comment on column payables.bill.external_settlements is
    'Direct settlements by a bank or card line or an advance: [{matchGroupId or advancePaymentId, amountMinor}].';

-- The clone copies the two new columns after step 10030 (the R2a functions stay as frozen in V103).
create function public.clone_payables_build_columns(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    update payables.payment t
    set vouchers = p.vouchers
    from payables.payment p
    where p.tenant_id = seed
      and p.vouchers <> '[]'::jsonb
      and t.id = remap_id(p.id, target);
    update payables.bill t
    set attachment_document_ids = (select coalesce(array_agg(remap_id(d, target)), '{}')
                                   from unnest(b.attachment_document_ids) d),
        external_settlements    = coalesce((select jsonb_agg(case
                                                                 when x ? 'matchGroupId' then jsonb_set(x, '{matchGroupId}',
                                                                     to_jsonb(remap_id((x ->> 'matchGroupId')::uuid, target)::text))
                                                                 when x ? 'advancePaymentId' then jsonb_set(x, '{advancePaymentId}',
                                                                     to_jsonb(remap_id((x ->> 'advancePaymentId')::uuid, target)::text))
                                                                 else x end)
                                            from jsonb_array_elements(b.external_settlements) x), '[]'::jsonb)
    from payables.bill b
    where b.tenant_id = seed
      and (cardinality(b.attachment_document_ids) > 0 or b.external_settlements <> '[]'::jsonb)
      and t.id = remap_id(b.id, target);
end
$fn$;
revoke execute on function public.clone_payables_build_columns(uuid, uuid) from public;
insert into tenant_clone_step (ordinal, module, clone_fn) values (10040, 'payables', 'clone_payables_build_columns');

-- Treasury contract: bill rows net of the expected withholding, plus payroll net pay still open.
create or replace view payables.v_cash_expectation with (security_invoker = true) as
select b.tenant_id,
       b.entity_id,
       'BILL:' || b.id::text                                                  as expectation_key,
       case when b.kind = 'EXPENSE_CLAIM' then 'OTHER' else 'SUPPLIER_BILL' end as category,
       'OUT'::text                                                            as direction,
       b.due_date,
       b.total_minor - b.allocated_minor - b.settled_externally_minor
           - case
                 when b.wht_tax_code is null or b.kind = 'EXPENSE_CLAIM' or b.total_minor = 0 then 0
                 else round(b.net_minor::numeric
                                * (b.total_minor - b.allocated_minor - b.settled_externally_minor)
                                / b.total_minor
                                * coalesce(substring(b.wht_tax_code from '([0-9]+)$')::int, 0) / 100)::bigint
             end                                                              as amount_minor,
       b.currency::text                                                       as currency,
       b.party_id                                                             as counterparty_party_id,
       case when b.kind = 'EXPENSE_CLAIM' then 'EMP:' else 'BILL:' end || b.id::text as reference,
       'APPROVED'::text                                                       as status
from payables.bill b
where b.state in ('APPROVED', 'PARTIALLY_PAID')
  and b.scheduled_run_id is null
  and b.kind <> 'CREDIT_NOTE'
union all
select r.tenant_id,
       r.entity_id,
       'RUN:' || r.id::text,
       'PAYMENT_RUN',
       'OUT',
       r.value_date,
       sum(p.amount_minor)::bigint,
       r.currency::text,
       null::uuid,
       r.number,
       case when r.state = 'RELEASED' then 'ISSUED' else 'SCHEDULED' end
from payables.payment_run r
         join payables.payment p on p.run_id = r.id and p.method = 'TRANSFER' and p.state in ('SCHEDULED', 'SENT')
where r.state in ('APPROVED', 'FILE_GENERATED', 'RELEASED')
group by r.tenant_id, r.entity_id, r.id, r.value_date, r.currency, r.number, r.state
union all
select p.tenant_id,
       p.entity_id,
       'CHEQUE:' || p.id::text,
       'CHEQUE',
       'OUT',
       p.cheque_date,
       p.amount_minor,
       p.currency::text,
       p.party_id,
       'PAY:' || p.number,
       'ISSUED'
from payables.payment p
where p.method = 'CHEQUE'
  and p.state in ('SENT', 'PRESENTED')
union all
select p.tenant_id,
       p.entity_id,
       'PAY:' || p.id::text,
       case when p.kind = 'TAX' and (p.allocations -> 0 ->> 'openItemKey') ~ '^(SI|SALTAX):' then 'PAYROLL'
            else 'OTHER' end,
       'OUT',
       p.needed_by,
       p.amount_minor,
       p.currency::text,
       p.party_id,
       coalesce(p.allocations -> 0 ->> 'openItemKey', 'PAY:' || p.number),
       p.state
from payables.payment p
where p.run_id is null
  and p.state in ('APPROVED', 'SCHEDULED')
union all
-- payroll net pay still open (PayrollImported credits PAYROLL_PAYABLE [PAYROLL:{yyyy-mm}]); due on the pay day of the
-- month after the period (legal_entity.settings.payables.payrollPayDay, default 3)
select o.tenant_id,
       o.entity_id,
       'PAYROLL:' || e.code || ':' || substring(o.item_key from 9),
       'PAYROLL',
       'OUT',
       (to_date(substring(o.item_key from 9) || '-01', 'YYYY-MM-DD') + interval '1 month')::date
           + (coalesce((e.settings -> 'payables' ->> 'payrollPayDay')::int, 3) - 1),
       -o.balance_minor,
       o.currency::text,
       null::uuid,
       o.item_key,
       'APPROVED'
from ledger.v_open_item o
         join public.legal_entity e on e.id = o.entity_id
where o.key_prefix = 'PAYROLL'
  and o.item_key ~ '^PAYROLL:[0-9]{4}-[0-9]{2}$'
  and o.balance_minor < 0;

revoke insert, update, delete, truncate on payables.v_cash_expectation from mizan_app;

-- Fix of V101: plpgsql resolves new.bill_id even in the untaken CASE branch, so the guard failed on payables.bill.
-- The row's bill id comes from to_jsonb instead, which works for both tables.
create or replace function payables.fn_bill_totals_guard() returns trigger
    language plpgsql
    security definer
    set search_path = payables, public, pg_temp
as
$fn$
declare
    b record;
    s record;
    bill_id uuid;
begin
    if tg_table_name = 'bill' then
        bill_id := new.id;
    elsif tg_op = 'DELETE' then
        bill_id := (to_jsonb(old) ->> 'bill_id')::uuid;
    else
        bill_id := (to_jsonb(new) ->> 'bill_id')::uuid;
    end if;
    select x.id, x.state, x.net_minor, x.vat_minor, x.rc_vat_minor into b
    from payables.bill x
    where x.id = bill_id;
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
