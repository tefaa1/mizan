-- V59_7_1: OPS lane bodies of the r2c contract stubs (r2c 3.1, 12.3) and the clone of the R2c settlement_line columns.

-- 1. v_order_charge: one row per fee of a courier line (R1 fees JSON) and one row per R2c line; statements POSTED,
-- BANKED or CLOSED. Same columns as the stub.
create or replace view settlement.v_order_charge with (security_invoker = true) as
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
       case when l.line_kind = 'FEE' then 'FEE' end::text as fee_type,
       -- a gateway's capture, refund and dispute lines carry their fee in the charged columns
       case when l.line_kind = 'FEE' or ct.kind = 'GATEWAY' then l.charged_fees_minor else l.item_net_minor end as net_minor,
       case when l.line_kind = 'FEE' or ct.kind = 'GATEWAY' then l.charged_vat_minor else l.item_vat_minor end as vat_minor,
       l.cost_minor,
       l.net_minor             as amount_minor,
       l.statement_date        as document_date
from settlement.settlement_line l
         join settlement.provider_contract ct on ct.id = l.contract_id
         join intake.v_statement s on s.id = l.statement_id
where s.state in ('POSTED', 'BANKED', 'CLOSED')
  and l.line_kind <> 'REMITTANCE'
union all
select l.tenant_id,
       l.entity_id,
       l.statement_id,
       l.id,
       l.statement_key,
       l.provider_party_id,
       ct.kind,
       l.carrier_party_id,
       'FEE',
       l.shipment_id,
       l.awb,
       null::uuid,
       l.order_number,
       null::text,
       null::text,
       null::text,
       null::int,
       f.key,
       (f.value ->> 'charged')::bigint,
       coalesce((f.value ->> 'chargedVat')::bigint, 0),
       null::bigint,
       l.net_minor,
       l.statement_date
from settlement.settlement_line l
         join settlement.provider_contract ct on ct.id = l.contract_id
         join intake.v_statement s on s.id = l.statement_id
         cross join lateral jsonb_each(l.fees) f
where s.state in ('POSTED', 'BANKED', 'CLOSED')
  and l.line_kind = 'REMITTANCE'
  and l.status = 'POSTED'
  and jsonb_typeof(f.value) = 'object'
  and (f.value ->> 'charged') is not null;

-- 2. fn_estimate_fees: the Java fee audit's rules (FeeSchedule: rate card band + extra kilogram, COD % clamped to
-- [min, max], return and refusal fees, aggregator fee; R2c: wallet label rates and flat COD fee, gateway capture fee),
-- in the rounding mode of the contract. VAT = net x vatRateBp. The zone is matched upper-cased.
create or replace function settlement.fn_round_bp(p_amount bigint, p_bp bigint, p_mode text) returns bigint
    language sql
    immutable
    set search_path = pg_catalog
as
$fn$
select (case coalesce(p_mode, 'HALF_UP')
            when 'DOWN' then trunc(v)
            when 'UP' then sign(v) * ceil(abs(v))
            when 'HALF_EVEN' then case when abs(v - trunc(v)) = 0.5 then 2 * round(v / 2) else round(v) end
            else round(v) end)::bigint
from (select coalesce(p_amount, 0)::numeric * coalesce(p_bp, 0) / 10000 as v) x
$fn$;

create or replace function settlement.fn_estimate_fees(p_entity uuid, p_provider uuid, p_carrier uuid, p_zone text,
                                                       p_weight_grams int, p_cod_minor bigint, p_gross_minor bigint,
                                                       p_outcome text, p_on date)
    returns table
            (
                fee_type  text,
                net_minor bigint,
                vat_minor bigint
            )
    language plpgsql
    stable
    security invoker
    set search_path = pg_catalog, public
as
$fn$
declare
    c        record;
    t        jsonb;
    mode     text;
    vat_bp   bigint;
    v_zone   text := upper(p_zone);
    delivery bigint;
    band     record;
    cod      bigint := 0;
    fees     jsonb := '{}'::jsonb;
    k        text;
    r        jsonb;
begin
    select v.contract_id, v.provider_kind, v.terms into c
    from settlement.v_contract_terms v
    where v.entity_id = p_entity
      and v.provider_party_id = p_provider
      and v.effective_from <= p_on
      and (v.effective_to is null or v.effective_to >= p_on);
    if not found then
        return;
    end if;
    t := c.terms;
    mode := t -> 'rounding' ->> 'mode';
    vat_bp := coalesce((t ->> 'vatRateBp')::bigint, (t ->> 'vatBp')::bigint, 0);

    if c.provider_kind in ('COURIER', 'AGGREGATOR') then
        if v_zone is not null and p_weight_grams is not null then
            select l.amount_minor, l.max_grams into band
            from settlement.rate_card_line l
            where l.contract_id = c.contract_id and l.zone = v_zone and l.service = 'STANDARD'
              and l.fee_type = 'DELIVERY' and l.max_grams >= p_weight_grams
            order by l.max_grams
            limit 1;
            if band.amount_minor is not null then
                delivery := band.amount_minor;
            else
                select l.amount_minor, l.max_grams into band
                from settlement.rate_card_line l
                where l.contract_id = c.contract_id and l.zone = v_zone and l.service = 'STANDARD'
                  and l.fee_type = 'DELIVERY'
                order by l.max_grams desc
                limit 1;
                if band.amount_minor is not null then
                    delivery := band.amount_minor + ceil((p_weight_grams - band.max_grams) / 1000.0)::bigint
                        * coalesce((t ->> 'extraKgMinor')::bigint, 0);
                end if;
            end if;
        end if;
        if coalesce(p_cod_minor, 0) > 0 and t ? 'codFee' then
            cod := least((t -> 'codFee' ->> 'maxMinor')::bigint, greatest((t -> 'codFee' ->> 'minMinor')::bigint,
                settlement.fn_round_bp(p_cod_minor, (t -> 'codFee' ->> 'rateBp')::bigint, mode)));
        end if;
        if p_outcome in ('DELIVERED', 'RTO', 'REFUSED') then
            if delivery is not null then
                fees := fees || jsonb_build_object('DELIVERY', delivery);
            end if;
            fees := fees || jsonb_build_object('COD_COLLECTION', cod);
            if p_outcome = 'RTO' then
                fees := fees || jsonb_build_object('RETURN', coalesce((t ->> 'returnFeeMinor')::bigint, 0));
            elsif p_outcome = 'REFUSED' then
                fees := fees || jsonb_build_object('REFUSAL',
                    coalesce((t -> 'refusalFee' ->> 'merchantMinor')::bigint, 0));
            end if;
            if c.provider_kind = 'AGGREGATOR' and t ? 'aggregatorFeeMinor' then
                fees := fees || jsonb_build_object('OTHER', (t ->> 'aggregatorFeeMinor')::bigint);
            end if;
        end if;
    elsif c.provider_kind = 'PLATFORM_WALLET' and p_outcome in ('DELIVERED', 'RTO', 'REFUSED') then
        if v_zone is not null and jsonb_typeof(t -> 'labelRates') = 'array' then
            for r in select x from jsonb_array_elements(t -> 'labelRates') x
                loop
                    if upper(r ->> 'zone') = v_zone then
                        delivery := (r ->> 'amountMinor')::bigint;
                        if p_weight_grams is not null and p_weight_grams > (r ->> 'maxGrams')::int then
                            delivery := delivery + ceil((p_weight_grams - (r ->> 'maxGrams')::int) / 1000.0)::bigint
                                * coalesce((t ->> 'extraKgMinor')::bigint, 0);
                        end if;
                        exit;
                    end if;
                end loop;
        end if;
        if delivery is not null then
            fees := fees || jsonb_build_object('SHIPPING_LABEL', delivery);
        end if;
        if coalesce(p_cod_minor, 0) > 0 and (t -> 'codFee' ->> 'flatMinor') is not null then
            fees := fees || jsonb_build_object('COD_FEE', (t -> 'codFee' ->> 'flatMinor')::bigint);
        end if;
    elsif c.provider_kind = 'GATEWAY' and p_outcome = 'CAPTURE' and jsonb_typeof(t -> 'captureFee') = 'object' then
        fees := fees || jsonb_build_object('CAPTURE', settlement.fn_round_bp(coalesce(p_gross_minor, 0),
            coalesce((t -> 'captureFee' ->> 'bp')::bigint, 0), 'HALF_UP')
            + coalesce((t -> 'captureFee' ->> 'flatMinor')::bigint, 0));
    end if;

    for k in select jsonb_object_keys(fees)
        loop
            fee_type := k;
            net_minor := (fees ->> k)::bigint;
            vat_minor := settlement.fn_round_bp(net_minor, vat_bp, mode);
            return next;
        end loop;
end
$fn$;

revoke execute on function settlement.fn_round_bp(bigint, bigint, text) from public;
grant execute on function settlement.fn_round_bp(bigint, bigint, text) to mizan_app;

-- 3. The clone copies the R2c settlement_line columns (same name, same tenant_clone_step row).
create or replace function clone_settlement_settlement_line(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    insert into settlement.settlement_line (id, tenant_id, entity_id, statement_id, statement_line_id, line_no,
                                            statement_key, statement_date, revision, provider_party_id,
                                            carrier_party_id, contract_id, line_role, match_method, status,
                                            shipment_id, awb, awb_normalized, order_number, statement_status,
                                            return_reason, shipment_status, billed_weight_grams, currency,
                                            cod_collected_minor, expected_cod_minor, fees, charged_fees_minor,
                                            expected_fees_minor, charged_vat_minor, expected_vat_minor, net_minor,
                                            variance_minor, exception_types, delivered_on, remit_lag_bd,
                                            superseded_by_statement_id, created_at, line_kind,
                                            transaction_ref, case_ref, payout_ref, sku, qty, item_net_minor,
                                            item_vat_minor, cost_minor, open_item_key)
    select remap_id(l.id, target), target, remap_id(l.entity_id, target), remap_id(l.statement_id, target),
           remap_id(l.statement_line_id, target), l.line_no, l.statement_key, l.statement_date, l.revision,
           remap_id(l.provider_party_id, target), remap_id(l.carrier_party_id, target),
           remap_id(l.contract_id, target), l.line_role, l.match_method, l.status, remap_id(l.shipment_id, target),
           l.awb, l.awb_normalized, l.order_number, l.statement_status, l.return_reason, l.shipment_status,
           l.billed_weight_grams, l.currency, l.cod_collected_minor, l.expected_cod_minor, l.fees,
           l.charged_fees_minor, l.expected_fees_minor, l.charged_vat_minor, l.expected_vat_minor, l.net_minor,
           l.variance_minor, l.exception_types, l.delivered_on, l.remit_lag_bd,
           remap_id(l.superseded_by_statement_id, target), l.created_at, l.line_kind, l.transaction_ref, l.case_ref,
           l.payout_ref, l.sku, l.qty, l.item_net_minor, l.item_vat_minor, l.cost_minor, ledger_clone_remap_key(l.open_item_key, target)
    from settlement.settlement_line l
    where l.tenant_id = seed;
end
$fn$;

-- 4. The R1 terms shape (contract_terms_valid) applies to COURIER and AGGREGATOR; the R2 kinds keep their own members
-- (r2a 2.8, r2c 3.2) and need only a terms object in the contract currency without inline rate card.
alter table settlement.provider_contract drop constraint provider_contract_terms_check;
alter table settlement.provider_contract add constraint provider_contract_terms_check check (
    case
        when kind in ('COURIER', 'AGGREGATOR') then settlement.contract_terms_valid(terms, currency)
        else jsonb_typeof(terms) = 'object' and (terms ->> 'currency') is not distinct from currency
            and not terms ? 'rateCard'
        end);
