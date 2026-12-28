-- V129: bodies of the tax evidence contract functions frozen in V127 (docs/spec/r2b.md 3.2, 4.5; lane TAX).
-- Signatures and column lists are unchanged; only the bodies are replaced.

-- Order reference as documents and orders are matched (r2b 4.5): Arabic-Indic digits to ASCII, upper case, no
-- whitespace, leading '#', 'SB' and '-' stripped. The Java twin is app.mizan.tax.internal.OrderReferences.
create function tax.fn_order_ref_norm(v text) returns text
    language sql
    immutable
    parallel safe
as
$fn$
select nullif(regexp_replace(regexp_replace(upper(translate(btrim(v), '٠١٢٣٤٥٦٧٨٩۰۱۲۳۴۵۶۷۸۹', '01234567890123456789')),
                                            '\s', '', 'g'), '^#?(SB)?-?', ''), '')
$fn$;

-- Fee-invoice tie-out per provider for one key month (r2b 3.2).
create or replace function tax.fn_fee_invoice_tieout(entity uuid, key_month text)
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
with ent as (select e.id, e.code, e.tenant_id from public.legal_entity e where e.id = entity),
     keyed as (select t.tax_key,
                      split_part(t.tax_key, ':', 2)                                                as provider_code,
                      coalesce(sum(t.functional_amount_minor) filter (where t.tax_role = 'BASE'), 0) as net_minor,
                      coalesce(sum(t.functional_amount_minor)
                               filter (where t.tax_role = 'TAX' and t.account_system_key = 'INPUT_VAT_PENDING'),
                               0)                                                                  as vat_minor
               from ledger.v_tax_posting t
               where t.entity_id = entity
                 and t.tax_key like 'FEEINV:%:' || fn_fee_invoice_tieout.key_month
               group by t.tax_key),
     providers as (select p.id as party_id, p.code, k.tax_key, k.net_minor, k.vat_minor
                   from keyed k
                            join public.party p on p.code = k.provider_code
                       and p.tenant_id = (select tenant_id from ent)
                   union
                   select p.id, p.code, 'FEEINV:' || p.code || ':' || fn_fee_invoice_tieout.key_month, 0, 0
                   from tax.e_invoice_document d
                            join public.party p on p.id = d.counterparty_party_id and p.kind = 'PROVIDER'
                   where d.entity_id = entity
                     and d.direction = 'RECEIVED'
                     and d.document_type = 'INVOICE'
                     and d.status = 'VALID'
                     and to_char(d.issued_on, 'YYYY-MM') = fn_fee_invoice_tieout.key_month
                     and not exists (select 1
                                     from keyed k
                                     where k.provider_code = p.code)),
     base as (select pr.*,
                     o.functional_balance_minor                           as pending,
                     o.opened_on,
                     coalesce((select ct.tolerance_minor
                               from settlement.v_contract_terms ct
                               where ct.entity_id = entity
                                 and ct.provider_party_id = pr.party_id
                               order by ct.effective_from desc
                               limit 1), 100)                             as tol,
                     (select be.payload ->> 'documentId'
                      from ledger.v_business_event be
                      where be.entity_id = entity
                        and be.event_key = 'FeeInvoiceEvidenced:' || (select code from ent) || ':' || pr.tax_key
                        and be.status in ('PENDING', 'POSTED')
                      limit 1)                                            as matched_doc
              from providers pr
                       left join ledger.v_open_item o on o.entity_id = entity and o.item_key = pr.tax_key),
     candidates as (select b.tax_key,
                           d.id,
                           d.internal_id,
                           d.issued_on,
                           d.net_minor,
                           d.vat_minor,
                           d.net_minor - b.net_minor                          as dnet,
                           d.vat_minor - b.vat_minor                          as dvat,
                           row_number() over (partition by b.tax_key
                               order by (b.matched_doc is not null and d.id::text = b.matched_doc) desc,
                                   (abs(d.net_minor - b.net_minor) <= b.tol and abs(d.vat_minor - b.vat_minor) <= b.tol) desc,
                                   abs(d.net_minor - b.net_minor) + abs(d.vat_minor - b.vat_minor), d.id) as rn
                    from base b
                             join tax.e_invoice_document d
                                  on d.entity_id = entity and d.counterparty_party_id = b.party_id
                                      and d.direction = 'RECEIVED' and d.document_type = 'INVOICE'
                                      and d.status = 'VALID'
                                      and (to_char(d.issued_on, 'YYYY-MM') = fn_fee_invoice_tieout.key_month
                                          or d.id::text = b.matched_doc))
select b.party_id,
       b.code,
       fn_fee_invoice_tieout.key_month,
       b.tax_key,
       b.net_minor::bigint,
       b.vat_minor::bigint,
       coalesce(b.pending, 0)::bigint,
       b.opened_on,
       c.id,
       c.internal_id,
       c.issued_on,
       c.net_minor,
       c.vat_minor,
       c.dnet::bigint,
       c.dvat::bigint,
       b.tol::bigint,
       case
           when b.matched_doc is not null then 'MATCHED'
           when c.id is null then 'MISSING'
           when abs(c.dnet) <= b.tol and abs(c.dvat) <= b.tol then 'CANDIDATE'
           else 'MISMATCH'
           end
from base b
         left join candidates c on c.tax_key = b.tax_key and c.rn = 1
order by b.code
$fn$;

-- Output-document coverage of one period (r2b 4.5). EG documents: VALID SENT rows of tax.e_invoice_document; KSA:
-- commerce.v_issued_document_ref (totals only; no credit-document detector).
create or replace function tax.fn_output_coverage(entity uuid, period_id uuid, today date)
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
with per as (select f.id, f.start_date, f.end_date
             from ledger.v_fiscal_period f
             where f.id = fn_output_coverage.period_id
               and f.entity_id = entity),
     ent as (select e.country_pack from public.legal_entity e where e.id = entity),
     -- Materialized: the join keys are computed (substr, fn_order_ref_norm) and row security hides the statistics, so
     -- joining the views directly ends in nested scans of the shipments for every posting.
     ship as materialized (select s.id, s.awb, s.order_id, s.order_number, 'SHIPMENT:' || s.awb as tax_key
                           from commerce.v_shipment s
                           where s.entity_id = entity),
     ord as materialized (select o.id, o.order_number, 'REFUND:' || o.id::text as tax_key,
                                 tax.fn_order_ref_norm(o.order_number) as norm
                          from commerce.v_order o
                          where o.entity_id = entity),
     post as materialized (select t.posting_id, t.tax_role, t.account_system_key, t.account_type,
                                  t.functional_amount_minor, t.document_date, t.tax_key, t.period_id
                           from ledger.v_tax_posting t
                           where t.entity_id = entity
                             and (t.tax_key like 'SHIPMENT:%' or t.tax_key like 'REFUND:%')),
     -- Orders with a delivery that posted output VAT in any period.
     sold as materialized (select distinct s.order_id
                           from post t
                                    join ship s on s.tax_key = t.tax_key
                           where t.tax_role = 'TAX'
                             and t.account_system_key = 'OUTPUT_VAT'
                             and t.functional_amount_minor < 0),
     -- Ledger side: tagged postings of the period resolved to orders.
     tagged as materialized (select t.posting_id,
                       t.tax_role,
                       t.account_system_key,
                       t.account_type,
                       t.functional_amount_minor as amt,
                       t.document_date,
                       t.tax_key,
                       s.id                      as shipment_id,
                       s.awb,
                       coalesce(s.order_id, ro.id) as order_id,
                       coalesce(s.order_number, ro.order_number) as order_number
                from post t
                         left join ship s on s.tax_key = t.tax_key
                         left join ord ro on ro.tax_key = t.tax_key
                where t.period_id = fn_output_coverage.period_id),
     sales as (select g.order_id,
                      min(g.order_number)                                                            as order_number,
                      sum(-g.amt) filter (where g.tax_role = 'TAX' and g.account_system_key = 'OUTPUT_VAT'
                          and g.amt < 0)                                                             as vat,
                      coalesce(sum(-g.amt) filter (where g.tax_role = 'BASE' and g.account_type = 'INCOME'
                          and g.amt < 0), 0)                                                         as net,
                      max(g.document_date)                                                           as event_date,
                      min(g.shipment_id::text)::uuid                                                 as shipment_id,
                      min(g.awb)                                                                     as awb
               from tagged g
               where g.order_id is not null
               group by g.order_id
               having sum(-g.amt) filter (where g.tax_role = 'TAX' and g.account_system_key = 'OUTPUT_VAT'
                   and g.amt < 0) > 0),
     returns as (select g.order_id,
                        min(g.order_number)                                          as order_number,
                        coalesce(g.awb, 'REFUND')                                    as awb,
                        min(g.shipment_id::text)::uuid                               as shipment_id,
                        sum(g.amt) filter (where g.tax_role = 'TAX' and g.account_system_key = 'OUTPUT_VAT'
                            and g.amt > 0)                                           as vat,
                        coalesce(sum(g.amt) filter (where g.tax_role = 'BASE' and g.amt > 0), 0) as net,
                        max(g.document_date)                                         as event_date
                 from tagged g
                 where g.order_id is not null
                 group by g.order_id, coalesce(g.awb, 'REFUND')
                 having sum(g.amt) filter (where g.tax_role = 'TAX' and g.account_system_key = 'OUTPUT_VAT'
                     and g.amt > 0) > 0),
     -- Document side, one shape for both packs.
     docs as materialized (select d.id,
                     coalesce(d.external_uuid, d.internal_id) as ref,
                     d.document_type,
                     d.issued_on,
                     d.net_minor,
                     d.vat_minor,
                     d.total_minor,
                     o.id                                     as order_id
              from tax.e_invoice_document d
                       left join ord o on o.norm = d.order_reference_normalized
              where d.entity_id = entity
                and d.direction = 'SENT'
                and d.status = 'VALID'
                and d.issued_on <= today
                and (select country_pack from ent) = 'EG'
              union all
              select null::uuid,
                     coalesce(r.document_uuid, r.document_number),
                     case when r.document_kind ilike '%CREDIT%' then 'CREDIT_NOTE' else 'INVOICE' end,
                     r.issued_on,
                     null::bigint,
                     null::bigint,
                     r.total_minor,
                     r.order_id
              from commerce.v_issued_document_ref r
              where r.entity_id = entity
                and r.issued_on <= today
                and (select country_pack from ent) = 'KSA'),
     sale_docs as (select d.order_id,
                          min(d.id::text)::uuid as id,
                          min(d.ref)            as ref,
                          sum(d.net_minor)      as net,
                          sum(d.vat_minor)      as vat,
                          sum(d.total_minor)    as total
                   from docs d
                   where d.document_type in ('INVOICE', 'RECEIPT')
                     and d.order_id is not null
                   group by d.order_id),
     credit_docs as (select distinct d.order_id
                     from docs d
                     where d.document_type in ('CREDIT_NOTE', 'RETURN_RECEIPT')
                       and d.order_id is not null),
     findings as (select 'DWD:' || ltrim(s.order_number, '#') as finding_key,
                         'DELIVERED_WITHOUT_DOCUMENT'         as type,
                         ltrim(s.order_number, '#')           as order_number,
                         s.awb,
                         s.shipment_id,
                         null::uuid                           as document_id,
                         null::text                           as document_ref,
                         s.net                                as ledger_net,
                         s.vat                                as ledger_vat,
                         null::bigint                         as doc_net,
                         null::bigint                         as doc_vat,
                         s.vat                                as diff,
                         s.event_date
                  from sales s
                  where not exists (select 1 from sale_docs sd where sd.order_id = s.order_id)
                  union all
                  select 'RWCD:' || ltrim(r.order_number, '#') || ':' || r.awb,
                         'RETURN_WITHOUT_CREDIT_DOCUMENT',
                         ltrim(r.order_number, '#'),
                         r.awb,
                         r.shipment_id,
                         null,
                         null,
                         r.net,
                         r.vat,
                         null,
                         null,
                         r.vat,
                         r.event_date
                  from returns r
                  where (select country_pack from ent) = 'EG'
                    and not exists (select 1 from credit_docs c where c.order_id = r.order_id)
                  union all
                  select 'DWO:' || d.ref,
                         'DOCUMENT_WITHOUT_ORDER',
                         null,
                         null,
                         null,
                         d.id,
                         d.ref,
                         null,
                         null,
                         d.net_minor,
                         d.vat_minor,
                         -coalesce(d.vat_minor, d.total_minor),
                         d.issued_on
                  from docs d
                  where d.issued_on between (select start_date from per) and (select end_date from per)
                    and d.document_type in ('INVOICE', 'RECEIPT')
                    and (d.order_id is null
                      or not exists (select 1 from sold where sold.order_id = d.order_id))
                  union all
                  select 'AM:' || ltrim(s.order_number, '#'),
                         'AMOUNT_MISMATCH',
                         ltrim(s.order_number, '#'),
                         s.awb,
                         s.shipment_id,
                         sd.id,
                         sd.ref,
                         s.net,
                         s.vat,
                         sd.net,
                         sd.vat,
                         case
                             when (select country_pack from ent) = 'KSA' then sd.total - (s.vat + s.net)
                             else sd.vat - s.vat end,
                         s.event_date
                  from sales s
                           join sale_docs sd on sd.order_id = s.order_id
                  where case
                            when (select country_pack from ent) = 'KSA' then abs(sd.total - (s.vat + s.net)) > 100
                            else abs(sd.vat - s.vat) > 100 end),
     resolutions as (select x ->> 'findingKey'                  as finding_key,
                            x ->> 'resolution'                  as resolution,
                            x ->> 'reasonCode'                  as reason_code,
                            x ->> 'note'                        as note,
                            x ->> 'documentRef'                 as document_ref,
                            (x ->> 'resolvedBy')::uuid          as resolved_by,
                            (x ->> 'resolvedAt')::timestamptz   as resolved_at
                     from tax.vat_return vr
                              cross join lateral jsonb_array_elements(vr.coverage_resolutions) x
                     where vr.entity_id = entity
                       and vr.kind = 'VAT'
                       and vr.period_id = fn_output_coverage.period_id)
select f.finding_key,
       f.type,
       f.order_number,
       f.awb,
       f.shipment_id,
       f.document_id,
       coalesce(r.document_ref, f.document_ref),
       f.ledger_net::bigint,
       f.ledger_vat::bigint,
       f.doc_net::bigint,
       f.doc_vat::bigint,
       f.diff::bigint,
       f.event_date,
       r.resolution,
       r.reason_code,
       r.note,
       r.resolved_by,
       r.resolved_at
from findings f
         left join resolutions r on r.finding_key = f.finding_key
where exists (select 1 from per)
order by f.type, f.finding_key
$fn$;

-- "VAT return vs authority documents" (r2b 4.5): ledger output VAT of the period against VALID documents, the
-- difference split into explained findings, refusal-fee VAT (never document-backed) and the unexplained rest.
create or replace function tax.fn_vat_vs_authority(entity uuid, period_id uuid, today date)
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
with per as (select f.start_date, f.end_date
             from ledger.v_fiscal_period f
             where f.id = fn_vat_vs_authority.period_id
               and f.entity_id = entity),
     led as (select coalesce(sum(-t.functional_amount_minor) filter (where t.functional_amount_minor < 0), 0) as sales,
                    coalesce(sum(t.functional_amount_minor) filter (where t.functional_amount_minor > 0), 0)  as returns,
                    coalesce(sum(-t.functional_amount_minor)
                             filter (where t.functional_amount_minor < 0 and t.tax_key like 'REFUSALFEE:%'), 0) as refusal
             from ledger.v_tax_posting t
             where t.entity_id = entity
               and t.period_id = fn_vat_vs_authority.period_id
               and t.tax_role = 'TAX'
               and t.account_system_key = 'OUTPUT_VAT'),
     doc as (select coalesce(sum(d.vat_minor) filter (where d.document_type in ('INVOICE', 'RECEIPT')), 0)  as sales,
                    coalesce(sum(d.vat_minor) filter (where d.document_type in ('CREDIT_NOTE', 'RETURN_RECEIPT')),
                             0)                                                                        as returns
             from tax.e_invoice_document d
             where d.entity_id = entity
               and d.direction = 'SENT'
               and d.status = 'VALID'
               and d.issued_on between (select start_date from per) and (select end_date from per)),
     expl as (select coalesce(sum(case
                                      when c.type = 'DELIVERED_WITHOUT_DOCUMENT' then c.ledger_vat_minor
                                      when c.type = 'AMOUNT_MISMATCH' then -c.difference_vat_minor
                                      when c.type = 'DOCUMENT_WITHOUT_ORDER' then c.difference_vat_minor
                                      else 0 end) filter (where c.type <> 'RETURN_WITHOUT_CREDIT_DOCUMENT'), 0) as sales,
                     coalesce(sum(c.ledger_vat_minor) filter (where c.type = 'RETURN_WITHOUT_CREDIT_DOCUMENT'), 0) as returns
              from tax.fn_output_coverage(entity, fn_vat_vs_authority.period_id, today) c
              where c.resolution is not null)
select 'SALES',
       l.sales::bigint,
       d.sales::bigint,
       (l.sales - d.sales)::bigint,
       e.sales::bigint,
       l.refusal::bigint,
       (l.sales - d.sales - e.sales - l.refusal)::bigint
from led l, doc d, expl e
where exists (select 1 from per)
union all
select 'RETURNS',
       l.returns::bigint,
       d.returns::bigint,
       (l.returns - d.returns)::bigint,
       e.returns::bigint,
       0::bigint,
       (l.returns - d.returns - e.returns)::bigint
from led l, doc d, expl e
where exists (select 1 from per)
$fn$;
