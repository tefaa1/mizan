-- V59_3: own riders (docs/spec/r2a.md 2.8): provider_contract.kind = PRODUCT's full list; v_contract_terms appends
-- settle_to_money_account_code (OWN_RIDERS terms member settleToMoneyAccountCode).

alter table settlement.provider_contract drop constraint provider_contract_kind_check;
alter table settlement.provider_contract add constraint provider_contract_kind_check
    check (kind in ('COURIER', 'AGGREGATOR', 'OWN_RIDERS', 'PLATFORM_WALLET', 'MARKETPLACE', 'GATEWAY'));

create or replace view settlement.v_contract_terms with (security_invoker = true) as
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
       c.terms,
       c.terms ->> 'settleToMoneyAccountCode'          as settle_to_money_account_code
from settlement.provider_contract c
join public.party p on p.id = c.provider_party_id
window versions as (partition by c.tenant_id, c.entity_id, c.provider_party_id order by c.version);
