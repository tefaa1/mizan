-- V59_7: platform wallets, gateway payouts and marketplace statements (docs/spec/r2c.md 2.7, 3.1).
-- OPS lane: clone_settlement_settlement_line must copy the new columns; v_order_charge and fn_estimate_fees bodies.

alter table settlement.provider_contract drop constraint provider_contract_kind_check;
alter table settlement.provider_contract add constraint provider_contract_kind_check
    check (kind in ('COURIER', 'AGGREGATOR', 'OWN_RIDERS', 'PLATFORM_WALLET', 'MARKETPLACE', 'GATEWAY'));

alter table settlement.settlement_line
    add column line_kind       text   not null default 'REMITTANCE',
    add column transaction_ref text   null,
    add column case_ref        text   null,
    add column payout_ref      text   null,
    add column sku             text   null,
    add column qty             int    null,
    add column item_net_minor  bigint null,
    add column item_vat_minor  bigint null,
    add column cost_minor      bigint null,
    add column open_item_key   text   null,
    add constraint settlement_line_line_kind_check check (line_kind in ('REMITTANCE', 'COD_CREDIT', 'PAYMENT_CREDIT',
        'FEE', 'PAYOUT', 'CAPTURE', 'REFUND', 'CHARGEBACK', 'CHARGEBACK_REVERSAL', 'CHARGEBACK_FEE', 'SALE', 'RETURN',
        'REIMBURSEMENT', 'RESERVE_HELD', 'RESERVE_RELEASED', 'CARRY_FORWARD', 'ADJUSTMENT'));

alter table settlement.settlement_line drop constraint settlement_line_match_method_check;
alter table settlement.settlement_line add constraint settlement_line_match_method_check
    check (match_method in ('EXACT_AWB', 'NORMALIZED_AWB', 'ORDER_NUMBER', 'OPEN_ITEM', 'NONE', 'TRANSACTION_REF',
                            'STATEMENT_REF'));
alter table settlement.settlement_line drop constraint settlement_line_exception_types_check;
alter table settlement.settlement_line add constraint settlement_line_exception_types_check
    check (exception_types <@ array ['FEE_OVERCHARGE', 'UNKNOWN_SHIPMENT', 'STATUS_CONFLICT', 'SHORT_COLLECTION',
        'DUPLICATE_CHARGE', 'WEIGHT_BAND_DISPUTE', 'GATEWAY_FEE_MISMATCH', 'CHARGEBACK', 'STATEMENT_GAP']::text[]);

-- Payout schedule of each contract version (treasury).
create view settlement.v_contract_schedule with (security_invoker = true) as
select c.tenant_id,
       c.entity_id,
       c.provider_party_id,
       p.code                                                     as provider_code,
       c.kind                                                     as provider_kind,
       c.id                                                       as contract_id,
       c.version,
       c.effective_from,
       (lead(c.effective_from) over versions) - 1                 as effective_to,
       c.currency,
       c.terms -> 'payout' ->> 'cycle'                            as payout_cycle,
       case
           when jsonb_typeof(c.terms -> 'payout' -> 'days') = 'array'
               then array(select jsonb_array_elements_text(c.terms -> 'payout' -> 'days'))
           when c.terms -> 'payout' ? 'payoutDay' then array [c.terms -> 'payout' ->> 'payoutDay']
           end::text[]                                            as payout_days,
       c.terms -> 'payout' ->> 'cycleEndDay'                      as cycle_end_day,
       (c.terms -> 'payout' ->> 'payoutOffsetDays')::int          as payout_offset_days,
       (c.terms -> 'payout' ->> 'minimumMinor')::bigint           as minimum_payout_minor,
       (c.terms -> 'reserve' ->> 'bp')::int                       as reserve_rate_bp,
       (c.terms -> 'reserve' ->> 'holdWeeks')::int                as reserve_hold_weeks,
       coalesce(c.terms -> 'payout' ->> 'remitsTo', c.terms ->> 'settleToMoneyAccountCode')
                                                                  as remits_to_money_account_code
from settlement.provider_contract c
         join public.party p on p.id = c.provider_party_id
window versions as (partition by c.tenant_id, c.entity_id, c.provider_party_id order by c.version);

-- One row per fee of a courier line and one row per R2c line, statements POSTED, BANKED or CLOSED (profitability).
-- CONTRACT STUB for the courier fee rows (R1 fees JSON unnesting): the OPS lane completes the body.
create view settlement.v_order_charge with (security_invoker = true) as
select l.tenant_id,
       l.entity_id,
       l.statement_id,
       l.id                    as statement_line_id,
       l.statement_key,
       l.provider_party_id,
       ct.kind                 as provider_kind,
       l.carrier_party_id,
       l.line_kind,
       l.shipment_id,
       l.awb,
       null::uuid              as order_id,
       l.order_number          as order_ref,
       l.transaction_ref,
       l.case_ref,
       l.sku,
       l.qty,
       null::text              as fee_type,
       l.item_net_minor        as net_minor,
       l.item_vat_minor        as vat_minor,
       l.cost_minor,
       l.net_minor             as amount_minor,
       l.statement_date        as document_date
from settlement.settlement_line l
         join settlement.provider_contract ct on ct.id = l.contract_id
         join intake.v_statement s on s.id = l.statement_id
where s.state in ('POSTED', 'BANKED', 'CLOSED')
  and l.line_kind <> 'REMITTANCE';

-- Fees the contract in force on p_on would charge for p_outcome (DELIVERED, RTO, REFUSED, CAPTURE).
-- CONTRACT STUB: the OPS lane writes the body (parity-tested with the Java fee audit, r2c 12.3).
create function settlement.fn_estimate_fees(p_entity uuid, p_provider uuid, p_carrier uuid, p_zone text,
                                            p_weight_grams int, p_cod_minor bigint, p_gross_minor bigint,
                                            p_outcome text, p_on date)
    returns table
            (
                fee_type  text,
                net_minor bigint,
                vat_minor bigint
            )
    language sql
    stable
    security invoker
    set search_path = pg_catalog, public
as
$fn$
select null::text, 0::bigint, 0::bigint
from settlement.provider_contract c
where c.entity_id = p_entity
  and c.provider_party_id = p_provider
  and c.effective_from <= p_on
  and false
$fn$;

-- Views are read-only for the application (schema default privileges would grant writes on new views).
do $views$
declare
    v text;
begin
    for v in select format('%I.%I', schemaname, viewname) from pg_views where schemaname = 'settlement'
        loop
            execute format('revoke insert, update, delete, truncate on %s from mizan_app', v);
        end loop;
end
$views$;
