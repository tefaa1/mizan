-- Settlement SQL contract (SPEC 4.4): the only way other modules read this schema. Columns of SPEC 4.4 come first and
-- keep their names; later columns are additions (allowed: add, never rename). Every view is security_invoker, so the
-- reader's tenant and entity policies apply (lanes rule 10, ADR-013). Design: docs/spec/settlement.md.

-- 1. Contract terms -------------------------------------------------------------------------------------------------
-- One row per contract version. effective_to is the day before the next version starts (null for the latest version);
-- a version replaced before it took effect has effective_to < effective_from and is never in force. The version in force
-- on d: effective_from <= d and (effective_to is null or effective_to >= d) - at most one row per entity and provider.
create view settlement.v_contract_terms with (security_invoker = true) as
select c.provider_party_id,
       p.code                                          as provider_code,
       c.kind                                          as provider_kind,
       c.id                                            as contract_id,
       c.version,
       c.effective_from,
       (lead(c.effective_from) over versions) - 1      as effective_to,
       c.currency,
       (c.terms -> 'tolerance' ->> 'minor')::bigint    as tolerance_minor,
       (c.terms -> 'tolerance' ->> 'bp')::int          as tolerance_bp,
       c.terms -> 'rounding' ->> 'mode'                as rounding_mode,
       c.terms -> 'rounding' ->> 'level'               as rounding_level,
       (c.terms -> 'lag' ->> 'expectedBd')::int        as expected_lag_bd,
       (c.terms -> 'lag' ->> 'graceBd')::int           as grace_bd,
       c.terms -> 'claimWindowsBd'                     as claim_windows,
       c.terms -> 'liability'                          as liability_rule,
       (c.terms ->> 'responseTimeBd')::int             as response_time_bd,
       c.calendar_id,
       c.tenant_id,
       c.entity_id,
       (c.terms ->> 'vatRateBp')::int                  as vat_rate_bp,
       c.terms -> 'payout' ->> 'cadence'               as payout_cadence,
       (c.terms -> 'payout' ->> 'minimumMinor')::bigint as payout_minimum_minor,
       (c.terms ->> 'aggregatorFeeMinor')::bigint      as aggregator_fee_minor,
       c.terms -> 'carriers'                           as carriers,
       c.terms
from settlement.provider_contract c
join public.party p on p.id = c.provider_party_id
window versions as (partition by c.tenant_id, c.entity_id, c.provider_party_id order by c.version);

comment on view settlement.v_contract_terms is
    'Provider contract versions with their terms flattened (SPEC 4.4). Disputes reads windows, liability and calendar here.';
comment on column settlement.v_contract_terms.provider_party_id is 'Courier or aggregator (public.party).';
comment on column settlement.v_contract_terms.provider_code is 'Party code, e.g. SWIFT; the prefix of statement keys.';
comment on column settlement.v_contract_terms.provider_kind is 'COURIER or AGGREGATOR (R1).';
comment on column settlement.v_contract_terms.contract_id is 'Contract version id.';
comment on column settlement.v_contract_terms.version is 'Version number per entity and provider, from 1.';
comment on column settlement.v_contract_terms.effective_from is 'First date the version applies to.';
comment on column settlement.v_contract_terms.effective_to is 'Last date the version applies to (day before the next version), null while open-ended.';
comment on column settlement.v_contract_terms.currency is 'ISO 4217 currency of the contract amounts.';
comment on column settlement.v_contract_terms.tolerance_minor is 'Absolute tolerance in minor units: variances up to max(tolerance_minor, expected x tolerance_bp / 10000) are not flagged.';
comment on column settlement.v_contract_terms.tolerance_bp is 'Relative tolerance in basis points of the expected amount.';
comment on column settlement.v_contract_terms.rounding_mode is 'HALF_UP, HALF_EVEN, DOWN or UP, for percentage fees and VAT.';
comment on column settlement.v_contract_terms.rounding_level is 'LINE (round per fee per line) or STATEMENT (round the statement total).';
comment on column settlement.v_contract_terms.expected_lag_bd is 'Contractual business days from delivery to remittance (v_provider_lag fallback).';
comment on column settlement.v_contract_terms.grace_bd is 'Business days of grace on top of the lag before a parcel is overdue.';
comment on column settlement.v_contract_terms.claim_windows is 'jsonb: exception type -> claim window in business days from the trigger date.';
comment on column settlement.v_contract_terms.liability_rule is 'jsonb: exception type (or DEFAULT) -> {"rule": FULL_EXPOSURE | DECLARED_VALUE_CAPPED | FLAT_CAP_BY_WEIGHT | VALUE_PLUS_SHIPPING, "capMinor"?, "weightCaps"?}.';
comment on column settlement.v_contract_terms.response_time_bd is 'Business days the provider has to answer a claim.';
comment on column settlement.v_contract_terms.calendar_id is 'Business calendar for lags, grace, claim windows and deadlines.';
comment on column settlement.v_contract_terms.tenant_id is 'Owning tenant.';
comment on column settlement.v_contract_terms.entity_id is 'Legal entity that holds the contract.';
comment on column settlement.v_contract_terms.vat_rate_bp is 'VAT rate on fees in basis points (1400 = 14%).';
comment on column settlement.v_contract_terms.payout_cadence is 'DAILY, TWICE_WEEKLY, WEEKLY, BIWEEKLY, MONTHLY or VIA_AGGREGATOR.';
comment on column settlement.v_contract_terms.payout_minimum_minor is 'Minimum payout; a smaller balance waits for the next cycle.';
comment on column settlement.v_contract_terms.aggregator_fee_minor is 'Aggregator fee per parcel (fee type OTHER), aggregators only.';
comment on column settlement.v_contract_terms.carriers is 'jsonb array of carrier party codes an aggregator uses, aggregators only.';
comment on column settlement.v_contract_terms.terms is 'The full SPEC 5.5a terms object without rateCard.';

-- 2. Settlement lines -----------------------------------------------------------------------------------------------
create view settlement.v_settlement_line with (security_invoker = true) as
select l.id,
       l.statement_id,
       l.statement_line_id,
       l.shipment_id,
       l.awb,
       l.carrier_party_id,
       l.match_method,
       l.status,
       l.cod_collected_minor,
       l.expected_cod_minor,
       l.fees,
       l.variance_minor,
       l.exception_types,
       l.tenant_id,
       l.entity_id,
       l.line_no,
       l.statement_key,
       l.statement_date,
       l.revision,
       l.provider_party_id,
       l.contract_id,
       l.line_role,
       l.awb_normalized,
       l.order_number,
       l.statement_status,
       l.return_reason,
       l.shipment_status,
       l.billed_weight_grams,
       l.currency,
       l.charged_fees_minor,
       l.expected_fees_minor,
       l.charged_vat_minor,
       l.expected_vat_minor,
       l.net_minor,
       l.delivered_on,
       l.remit_lag_bd,
       l.superseded_by_statement_id
from settlement.settlement_line l;

comment on view settlement.v_settlement_line is
    'Per-line settlement results (SPEC 4.4): match, fee audit, COD check, exceptions and lifecycle of each statement line.';
comment on column settlement.v_settlement_line.id is 'Settlement line id.';
comment on column settlement.v_settlement_line.statement_id is 'intake.v_statement.id.';
comment on column settlement.v_settlement_line.statement_line_id is 'intake.v_statement_line.id.';
comment on column settlement.v_settlement_line.shipment_id is 'commerce.v_shipment.id, null when unmatched or matched to a go-live item only.';
comment on column settlement.v_settlement_line.awb is 'AWB as printed on the statement.';
comment on column settlement.v_settlement_line.carrier_party_id is 'Carrier that moved the parcel (for aggregator lines the named carrier).';
comment on column settlement.v_settlement_line.match_method is 'EXACT_AWB, NORMALIZED_AWB, ORDER_NUMBER, OPEN_ITEM or NONE.';
comment on column settlement.v_settlement_line.status is 'HELD, POSTED or SUPERSEDED.';
comment on column settlement.v_settlement_line.cod_collected_minor is 'COD credited on the line (signed).';
comment on column settlement.v_settlement_line.expected_cod_minor is 'Explained expected COD, null when unmatched.';
comment on column settlement.v_settlement_line.fees is 'jsonb: fee type -> {"charged", "expected", "chargedVat", "expectedVat"} in minor units, fees net of VAT.';
comment on column settlement.v_settlement_line.variance_minor is 'Expected net minus printed net (positive = merchant short), null without an expectation.';
comment on column settlement.v_settlement_line.exception_types is 'Exception types raised for the line.';
comment on column settlement.v_settlement_line.tenant_id is 'Owning tenant.';
comment on column settlement.v_settlement_line.entity_id is 'Legal entity of the statement.';
comment on column settlement.v_settlement_line.line_no is 'Line number on the statement.';
comment on column settlement.v_settlement_line.statement_key is '{providerCode}:{statementRef}.';
comment on column settlement.v_settlement_line.statement_date is 'Statement date.';
comment on column settlement.v_settlement_line.revision is 'Statement revision.';
comment on column settlement.v_settlement_line.provider_party_id is 'Statement counterparty (courier or aggregator).';
comment on column settlement.v_settlement_line.contract_id is 'Contract version that priced the expected fees.';
comment on column settlement.v_settlement_line.line_role is 'PARCEL, ADJUSTMENT or OTHER.';
comment on column settlement.v_settlement_line.awb_normalized is 'Canonical AWB.';
comment on column settlement.v_settlement_line.order_number is 'Order number as printed (canonical digits).';
comment on column settlement.v_settlement_line.statement_status is 'Canonical status printed on the statement.';
comment on column settlement.v_settlement_line.return_reason is 'REFUSED or UNREACHABLE for returns.';
comment on column settlement.v_settlement_line.shipment_status is 'Commerce feed status when settled.';
comment on column settlement.v_settlement_line.billed_weight_grams is 'Weight billed by the provider, when printed.';
comment on column settlement.v_settlement_line.currency is 'ISO 4217 currency of the amounts.';
comment on column settlement.v_settlement_line.charged_fees_minor is 'Sum of charged fees, net of VAT.';
comment on column settlement.v_settlement_line.expected_fees_minor is 'Sum of expected fees, net of VAT.';
comment on column settlement.v_settlement_line.charged_vat_minor is 'VAT charged on the fees.';
comment on column settlement.v_settlement_line.expected_vat_minor is 'VAT expected on the expected fees.';
comment on column settlement.v_settlement_line.net_minor is 'Printed net of the line.';
comment on column settlement.v_settlement_line.delivered_on is 'Delivery date of the matched shipment.';
comment on column settlement.v_settlement_line.remit_lag_bd is 'Delivery-to-remittance lag sample in business days.';
comment on column settlement.v_settlement_line.superseded_by_statement_id is 'Revision that superseded the line.';

-- 3. Provider lag ---------------------------------------------------------------------------------------------------
-- Per entity and statement provider: P50/P90 of the business-day lag from delivery to the first remitting statement,
-- over the POSTED lag samples of settlement_line whose statement date lies in the 180 calendar days up to the tenant's
-- business date (tenant.as_of_date, the SQL twin of AppClock.today()). Below 30 samples both percentiles fall back to
-- the expected lag of the contract in force on the business date (source CONTRACT). threshold_bd is the overdue
-- threshold: a parcel whose open item is more than threshold_bd business days old is overdue (age > p90 + grace).
-- Source decision (docs/spec/settlement.md, D4): samples come from settlement's own lines, not from ledger.v_open_item
-- joined to commerce.v_shipment, so the view depends on no other module and excludes recoveries and write-offs.
create view settlement.v_provider_lag with (security_invoker = true) as
with contract_in_force as (
    select distinct on (c.tenant_id, c.entity_id, c.provider_party_id)
           c.tenant_id,
           c.entity_id,
           c.provider_party_id,
           c.id                                     as contract_id,
           (c.terms -> 'lag' ->> 'expectedBd')::int as expected_lag_bd,
           (c.terms -> 'lag' ->> 'graceBd')::int    as grace_bd,
           t.as_of_date
    from settlement.provider_contract c
    join public.tenant t on t.id = c.tenant_id
    where c.effective_from <= t.as_of_date
    order by c.tenant_id, c.entity_id, c.provider_party_id, c.version desc
),
history as (
    select l.tenant_id,
           l.entity_id,
           l.provider_party_id,
           count(*)::int                                                   as sample_size,
           percentile_cont(0.5) within group (order by l.remit_lag_bd)     as p50,
           percentile_cont(0.9) within group (order by l.remit_lag_bd)     as p90,
           max(t.as_of_date)                                               as as_of_date
    from settlement.settlement_line l
    join public.tenant t on t.id = l.tenant_id
    where l.status = 'POSTED'
      and l.remit_lag_bd is not null
      and l.statement_date > t.as_of_date - 180
      and l.statement_date <= t.as_of_date
    group by l.tenant_id, l.entity_id, l.provider_party_id
),
combined as (
    select coalesce(k.tenant_id, h.tenant_id)                 as tenant_id,
           coalesce(k.entity_id, h.entity_id)                 as entity_id,
           coalesce(k.provider_party_id, h.provider_party_id) as provider_party_id,
           coalesce(h.sample_size, 0)                         as sample_size,
           h.p50,
           h.p90,
           k.contract_id,
           k.expected_lag_bd,
           k.grace_bd,
           coalesce(k.as_of_date, h.as_of_date)               as as_of_date
    from contract_in_force k
    full join history h
              on h.tenant_id = k.tenant_id and h.entity_id = k.entity_id
                  and h.provider_party_id = k.provider_party_id
),
measured as (
    select c.*,
           c.sample_size >= 30 as from_history,
           case when c.sample_size >= 30 then round(c.p50::numeric, 1) else c.expected_lag_bd::numeric end as p50_value,
           case when c.sample_size >= 30 then round(c.p90::numeric, 1) else c.expected_lag_bd::numeric end as p90_value
    from combined c
    where c.sample_size >= 30 or c.contract_id is not null
)
select m.provider_party_id,
       m.sample_size,
       m.p50_value                                                  as p50_bd,
       m.p90_value                                                  as p90_bd,
       case when m.from_history then 'HISTORY' else 'CONTRACT' end  as source,
       m.tenant_id,
       m.entity_id,
       m.contract_id,
       m.expected_lag_bd,
       m.grace_bd,
       floor(m.p90_value + coalesce(m.grace_bd, 0))::int            as threshold_bd,
       m.as_of_date
from measured m;

comment on view settlement.v_provider_lag is
    'Delivery-to-remittance lag per entity and provider (SPEC 4.4): P50/P90 from 30+ recent samples, else the contract lag.';
comment on column settlement.v_provider_lag.provider_party_id is 'Statement provider (courier or aggregator) whose remittances are measured.';
comment on column settlement.v_provider_lag.sample_size is 'Number of lag samples in the window (also when source = CONTRACT).';
comment on column settlement.v_provider_lag.p50_bd is 'Median lag in business days (one decimal), or the contract''s expected lag.';
comment on column settlement.v_provider_lag.p90_bd is '90th percentile lag in business days (one decimal), or the contract''s expected lag.';
comment on column settlement.v_provider_lag.source is 'HISTORY (30 or more samples) or CONTRACT (fallback to the expected lag of the contract in force).';
comment on column settlement.v_provider_lag.tenant_id is 'Owning tenant.';
comment on column settlement.v_provider_lag.entity_id is 'Legal entity.';
comment on column settlement.v_provider_lag.contract_id is 'Contract version in force on the business date, null when none.';
comment on column settlement.v_provider_lag.expected_lag_bd is 'Expected lag of the contract in force.';
comment on column settlement.v_provider_lag.grace_bd is 'Grace of the contract in force.';
comment on column settlement.v_provider_lag.threshold_bd is 'Overdue threshold: floor(p90_bd + grace_bd); overdue when the open item is older than this many business days.';
comment on column settlement.v_provider_lag.as_of_date is 'Business date the window and the contract were evaluated on.';

grant select on settlement.v_contract_terms, settlement.v_settlement_line, settlement.v_provider_lag to mizan_app;
