-- V127: VAT and WHT return contract (docs/spec/r2b.md 3.2). Box maps are versioned SQL functions (a locked snapshot
-- names its map). fn_fee_invoice_tieout, fn_output_coverage and fn_vat_vs_authority are CONTRACT STUBS (typed column
-- lists; the TAX lane writes the bodies).

create function tax.fn_box_eg_vat_v1(tax_code text, tax_role text, account_system_key text, account_type text)
    returns text
    language sql
    immutable
as
$fn$
select case
           when tax_role = 'BASE' and tax_code in ('EG-VAT-14', 'EG-VAT-10-PRO') and account_type = 'INCOME' then 'O1'
           when tax_role = 'TAX' and tax_code in ('EG-VAT-14', 'EG-VAT-10-PRO') and account_system_key = 'OUTPUT_VAT'
               then 'O2'
           when tax_role = 'BASE' and tax_code = 'EG-EXEMPT' and account_type = 'INCOME' then 'O3'
           when tax_role = 'BASE' and tax_code = 'EG-RC-14' then 'RC1'
           when tax_role = 'TAX' and tax_code = 'EG-RC-14' and account_type = 'LIABILITY' then 'RC2'
           when tax_role = 'BASE' and tax_code in ('EG-VAT-14', 'EG-VAT-10-PRO', 'EG-VAT-14-IN', 'EG-VAT-14-PEND')
               and account_type <> 'INCOME' then 'I1'
           when tax_role = 'TAX' and tax_code in ('EG-VAT-14', 'EG-VAT-10-PRO', 'EG-VAT-14-IN')
               and account_system_key = 'INPUT_VAT' then 'I2'
           when tax_role = 'TAX' and tax_code = 'EG-RC-14' and account_type = 'ASSET' then 'I3'
           end
$fn$;

create function tax.fn_box_eg_wht_v1(tax_code text, tax_role text, account_system_key text) returns text
    language sql
    immutable
as
$fn$
select case
           when tax_role = 'TAX' and account_system_key = 'WHT_PAYABLE' then
               case tax_code when 'EG-WHT-1' then 'W1' when 'EG-WHT-3' then 'W2' when 'EG-WHT-5' then 'W3' end
           end
$fn$;

-- Postings of one return: boxed, in periods ending on or before period_end, numbered up to the watermark, and not
-- already in the previous return. Sign: credit + for O*, RC2, W*; debit + for RC1, I*.
create function tax.fn_return_postings(entity uuid, box_map text, period_end date, watermark bigint,
                                       prev_period_end date, prev_watermark bigint)
    returns table
            (
                posting_id         uuid,
                journal_id         uuid,
                journal_number     text,
                entity_seq         bigint,
                document_date      date,
                period_code        text,
                account_code       text,
                account_system_key text,
                tax_code           text,
                tax_role           text,
                tax_key            text,
                box                text,
                amount_minor       bigint,
                source_module      text,
                source_type        text,
                source_id          uuid
            )
    language sql
    stable
    security invoker
as
$fn$
with boxed as (select t.*,
                      case box_map
                          when 'EG-VAT-v1'
                              then tax.fn_box_eg_vat_v1(t.tax_code, t.tax_role, t.account_system_key, t.account_type)
                          when 'EG-WHT-v1' then tax.fn_box_eg_wht_v1(t.tax_code, t.tax_role, t.account_system_key)
                          end as box
               from ledger.v_tax_posting t
               where t.entity_id = entity
                 and t.period_end <= fn_return_postings.period_end
                 and t.entity_seq <= coalesce(watermark, ledger.fn_entity_seq_high_water(entity))
                 and not (prev_period_end is not null and t.period_end <= prev_period_end
                     and t.entity_seq <= coalesce(prev_watermark, 0)))
select b.posting_id, b.journal_id, b.journal_number::text, b.entity_seq, b.document_date, b.period_code,
       b.account_code, b.account_system_key, b.tax_code, b.tax_role, b.tax_key, b.box,
       (case when b.box in ('RC1', 'I1', 'I2', 'I3') then 1 else -1 end * b.functional_amount_minor)::bigint,
       b.source_module, b.source_type, b.source_id
from boxed b
where b.box is not null
$fn$;

create view tax.v_vat_return with (security_invoker = true) as
select r.tenant_id,
       r.entity_id,
       r.id,
       r.kind,
       r.authority_party_id,
       r.period_id,
       r.period_code,
       r.period_start,
       r.period_end,
       r.state,
       r.prev_return_id,
       r.box_map,
       r.boxes,
       r.coverage_resolutions,
       r.built_by,
       r.built_at,
       r.built_on,
       r.reviewed_by,
       r.reviewed_at,
       r.locked_by,
       r.locked_at,
       r.locked_on,
       r.watermark_seq,
       r.prev_watermark_seq,
       r.prev_period_end,
       r.snapshot_sha256,
       r.net_minor,
       r.currency,
       r.settlement_event_key,
       r.payment_open_item_key,
       r.due_on,
       r.filed_by,
       r.filed_at,
       r.filed_on,
       r.filing_reference,
       r.version,
       r.created_at,
       encode(r.snapshot_sha256, 'hex') as snapshot_sha256_hex
from tax.vat_return r;

create function tax.fn_fee_invoice_tieout(entity uuid, key_month text)
    returns table
            (
                provider_party_id    uuid,
                provider_code        text,
                key_month            text,
                feeinv_key           text,
                statements_net_minor bigint,
                statements_vat_minor bigint,
                pending_vat_minor    bigint,
                pending_since        date,
                document_id          uuid,
                document_internal_id text,
                document_issued_on   date,
                document_net_minor   bigint,
                document_vat_minor   bigint,
                difference_net_minor bigint,
                difference_vat_minor bigint,
                tolerance_minor      bigint,
                status               text
            )
    language sql
    stable
    security invoker
as
$fn$
select null::uuid, null::text, key_month, null::text, 0::bigint, 0::bigint, 0::bigint, null::date, d.id, d.internal_id,
       d.issued_on, d.net_minor, d.vat_minor, 0::bigint, 0::bigint, 0::bigint, null::text
from tax.e_invoice_document d
where d.entity_id = entity
  and false
$fn$;

create function tax.fn_output_coverage(entity uuid, period_id uuid, today date)
    returns table
            (
                finding_key          text,
                type                 text,
                order_number         text,
                awb                  text,
                shipment_id          uuid,
                document_id          uuid,
                document_ref         text,
                ledger_net_minor     bigint,
                ledger_vat_minor     bigint,
                document_net_minor   bigint,
                document_vat_minor   bigint,
                difference_vat_minor bigint,
                event_date           date,
                resolution           text,
                reason_code          text,
                resolution_note      text,
                resolved_by          uuid,
                resolved_at          timestamptz
            )
    language sql
    stable
    security invoker
as
$fn$
select null::text, null::text, null::text, null::text, null::uuid, d.id, d.internal_id, 0::bigint, 0::bigint,
       d.net_minor, d.vat_minor, 0::bigint, d.issued_on, null::text, null::text, null::text, null::uuid,
       null::timestamptz
from tax.e_invoice_document d
where d.entity_id = entity
  and d.issued_on <= today
  and false
$fn$;

create function tax.fn_vat_vs_authority(entity uuid, period_id uuid, today date)
    returns table
            (
                side                      text,
                ledger_vat_minor          bigint,
                documented_vat_minor      bigint,
                difference_minor          bigint,
                explained_minor           bigint,
                not_document_backed_minor bigint,
                unexplained_minor         bigint
            )
    language sql
    stable
    security invoker
as
$fn$
select null::text, 0::bigint, 0::bigint, 0::bigint, 0::bigint, 0::bigint, 0::bigint
from tax.e_invoice_document d
where d.entity_id = entity
  and d.issued_on <= today
  and false
$fn$;

-- Treasury contract (r2c 3.1, r2-integration 4.5): LOCKED and FILED returns whose payment item is still open.
create view tax.v_cash_expectation with (security_invoker = true) as
select r.tenant_id,
       r.entity_id,
       case r.kind when 'VAT' then 'VAT:' else 'WHT:' end || e.code || ':' || r.period_code as expectation_key,
       case r.kind when 'VAT' then 'VAT' else 'WITHHOLDING' end                           as category,
       case when r.net_minor < 0 then 'IN' else 'OUT' end                                 as direction,
       r.due_on                                                                           as due_date,
       abs(o.balance_minor)::bigint                                                       as amount_minor,
       r.currency::text                                                                   as currency,
       r.authority_party_id                                                               as counterparty_party_id,
       r.payment_open_item_key                                                            as reference,
       case r.kind when 'VAT' then 'VAT return ' else 'WHT return ' end || r.period_code  as label,
       r.state                                                                            as status
from tax.vat_return r
         join public.legal_entity e on e.id = r.entity_id
         join ledger.v_open_item o on o.entity_id = r.entity_id and o.item_key = r.payment_open_item_key
where r.state in ('LOCKED', 'FILED')
  and r.payment_open_item_key is not null
  and o.balance_minor <> 0;

-- Views are read-only for the application (schema default privileges would grant writes on new views).
do $views$
declare
    v text;
begin
    for v in select format('%I.%I', schemaname, viewname) from pg_views where schemaname = 'tax'
        loop
            execute format('revoke insert, update, delete, truncate on %s from mizan_app', v);
        end loop;
end
$views$;
