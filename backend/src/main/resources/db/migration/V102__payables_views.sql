-- V102: payables read contract (docs/spec/r2a.md 3; r2c 3.1 for v_cash_expectation).

create view payables.v_bill with (security_invoker = true) as
select b.tenant_id,
       b.entity_id,
       b.id,
       b.number,
       b.kind,
       b.state,
       b.party_id,
       b.party_kind,
       case when b.party_kind = 'SUPPLIER' then b.party_id end                       as supplier_party_id,
       b.vendor_invoice_number,
       b.bill_date,
       b.received_on,
       b.due_date,
       b.currency,
       b.category,
       b.net_minor,
       b.vat_minor,
       b.rc_vat_minor,
       b.total_minor,
       b.allocated_minor,
       b.cleared_minor,
       b.settled_externally_minor,
       b.total_minor - b.cleared_minor - b.settled_externally_minor                  as open_minor,
       b.wht_tax_code,
       b.source,
       b.e_invoice_document_id,
       b.evidence_status,
       b.consignment_ref,
       b.advance_payment_id,
       b.related_bill_id,
       b.on_hold,
       b.approved_on,
       b.paid_on,
       b.voided_on,
       b.scheduled_run_id,
       case when b.kind = 'EXPENSE_CLAIM' then 'EMP:' else 'BILL:' end || b.id::text as open_item_key,
       b.created_at
from payables.bill b;

create view payables.v_bill_line with (security_invoker = true) as
select l.tenant_id,
       l.entity_id,
       l.id,
       l.bill_id,
       l.line_no,
       l.description,
       l.item_code,
       l.sku,
       l.quantity,
       l.unit_price_minor,
       l.net_minor,
       l.vat_rate_bp,
       l.vat_minor,
       l.rc_vat_minor,
       l.tax_code,
       l.vat_treatment,
       l.account_id,
       l.account_code,
       l.cost_center,
       l.expense_category,
       l.cost_component,
       l.receipt_document_id,
       l.party_id
from payables.bill_line l;

create view payables.v_payment with (security_invoker = true) as
select p.tenant_id,
       p.entity_id,
       p.id,
       p.number,
       p.kind,
       p.method,
       p.state,
       p.party_id,
       p.refund_id,
       p.run_id,
       r.number                                                                         as run_number,
       p.money_account_id,
       p.currency,
       p.gross_minor,
       p.discount_minor,
       p.wht_minor,
       p.amount_minor,
       p.purpose,
       p.needed_by,
       p.cheque_number,
       p.cheque_date,
       p.end_to_end_id,
       p.released_on,
       p.presented_on,
       p.cleared_on,
       p.failed_on,
       p.match_group_id,
       case
           when p.state not in ('SENT', 'PRESENTED', 'CLEARED') or p.method = 'CASH' then null
           when p.method = 'CHEQUE' then 'PAY:CHQ:' || coalesce(m.code, '?') || ':' || p.cheque_number
           when r.number is not null then 'PAY:' || r.number || ':' || p.number
           else 'PAY:' || p.number end                                                  as in_transit_key,
       case p.kind when 'ADVANCE' then 'ADV:' || p.id::text when 'PREPAYMENT' then 'SUPADV:' || p.id::text end
                                                                                        as advance_key,
       case
           when p.kind in ('ADVANCE', 'PREPAYMENT')
               then p.amount_minor - p.advance_settled_minor - p.advance_returned_minor
           else 0 end                                                                   as advance_open_minor
from payables.payment p
         left join payables.payment_run r on r.id = p.run_id
         left join banking.v_money_account m on m.id = p.money_account_id;

create view payables.v_payment_allocation with (security_invoker = true) as
select p.tenant_id,
       p.entity_id,
       p.id            as payment_id,
       a."billId"      as bill_id,
       a."openItemKey" as open_item_key,
       a."accountKey"  as account_key,
       p.currency,
       a."amountMinor" as amount_minor,
       coalesce(a."discountMinor", 0) as discount_minor,
       coalesce(a."whtMinor", 0)      as wht_minor,
       a."whtBaseMinor" as wht_base_minor,
       a."whtTaxCode"  as wht_tax_code,
       p.party_id,
       p.state         as payment_state
from payables.payment p
         cross join lateral jsonb_to_recordset(p.allocations) as a("billId" uuid, "openItemKey" text, "accountKey" text,
                                                                   "amountMinor" bigint, "discountMinor" bigint,
                                                                   "whtMinor" bigint, "whtBaseMinor" bigint,
                                                                   "whtTaxCode" text);

create view payables.v_payment_run with (security_invoker = true) as
select r.tenant_id,
       r.entity_id,
       r.id,
       r.number,
       r.state,
       r.money_account_id,
       r.currency,
       r.proposed_on,
       r.value_date,
       r.total_minor,
       r.transfer_total_minor,
       r.cheque_total_minor,
       r.payment_count,
       r.prepared_by,
       r.approved_at,
       r.released_by,
       r.released_on,
       r.confirmed_on,
       r.file_version,
       (f.f ->> 'documentId')::uuid as current_file_document_id,
       f.f ->> 'sha256Hex'          as current_file_sha256
from payables.payment_run r
         left join lateral (select x as f
                            from jsonb_array_elements(r.files) x
                            where (x ->> 'version')::int = r.file_version
                              and x ->> 'voidedAt' is null
                            limit 1) f on true;

create view payables.v_ap_open with (security_invoker = true) as
select b.tenant_id,
       b.entity_id,
       'BILL'::text                                                       as source_kind,
       b.id                                                               as source_id,
       b.number,
       b.kind,
       b.party_id,
       b.currency,
       b.due_date,
       case when b.kind = 'CREDIT_NOTE' then -1 else 1 end
           * (b.total_minor - b.allocated_minor - b.settled_externally_minor) as open_minor,
       b.state,
       b.on_hold
from payables.bill b
where b.state in ('APPROVED', 'SCHEDULED', 'PARTIALLY_PAID')
union all
select p.tenant_id,
       p.entity_id,
       'PAYMENT',
       p.id,
       p.number,
       p.kind,
       p.party_id,
       p.currency,
       coalesce(p.needed_by, r.value_date),
       case when p.kind = 'PREPAYMENT' then -p.amount_minor else p.amount_minor end,
       p.state,
       false
from payables.payment p
         left join payables.payment_run r on r.id = p.run_id
where p.state in ('APPROVED', 'SCHEDULED')
  and p.kind <> 'BILL';

-- Treasury contract (r2c 3.1). PAY lane: the expected withholding on bill rows and the payroll rows
-- (PAYROLL:{entityCode}:{yyyy-mm} from ledger.v_open_item) are still to add.
create view payables.v_cash_expectation with (security_invoker = true) as
select b.tenant_id,
       b.entity_id,
       'BILL:' || b.id::text                                                  as expectation_key,
       case when b.kind = 'EXPENSE_CLAIM' then 'OTHER' else 'SUPPLIER_BILL' end as category,
       'OUT'::text                                                            as direction,
       b.due_date,
       b.total_minor - b.allocated_minor - b.settled_externally_minor         as amount_minor,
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
  and p.state in ('APPROVED', 'SCHEDULED');

-- Views are read-only for the application (schema default privileges would grant writes on new views).
do $views$
declare
    v text;
begin
    for v in select format('%I.%I', schemaname, viewname) from pg_views where schemaname = 'payables'
        loop
            execute format('revoke insert, update, delete, truncate on %s from mizan_app', v);
        end loop;
end
$views$;
