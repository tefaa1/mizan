-- V89_7: the COD waterfall with platform wallets and marketplaces (docs/spec/r2c.md 3.5; the function body is V80's plus
-- two rules). A platform wallet statement moves collected COD into the wallet, a money account, so it counts as banked at
-- the gross COD (the wallet's fees are charged to the wallet, not to the COD). Marketplace and gateway balances are not
-- courier cash: their PROVIDER_PAYABLE and REMITTANCE_IN_TRANSIT items stay out of the waterfall.
CREATE OR REPLACE FUNCTION reporting.fn_courier_flows(p_entity uuid, p_from date, p_to date)
 RETURNS TABLE(collected_minor bigint, exchanges_minor bigint, return_pickups_minor bigint, opening_minor bigint, fees_minor bigint, s_bank_minor bigint, banked_minor bigint, s_recovery_minor bigint, recovered_minor bigint, written_off_minor bigint, delta_minor bigint, other_minor bigint)
 LANGUAGE sql
 STABLE
AS $function$
with s_acc as (select a.id, a.system_key
               from ledger.v_account a
               where a.entity_id = p_entity
                 and a.system_key in ('CASH_AT_COURIER', 'REMITTANCE_IN_TRANSIT', 'PROVIDER_PAYABLE')),
     bank_acc as (select distinct m.ledger_account_id as id
                  from banking.v_money_account m
                  where m.entity_id = p_entity
                    and m.ledger_account_id is not null),
     not_couriers as (select distinct c.provider_code
                      from settlement.v_contract_terms c
                      where c.entity_id = p_entity
                        and c.provider_kind in ('MARKETPLACE', 'GATEWAY')),
     p as (select p.journal_id,
                  p.functional_amount_minor as amt,
                  p.open_item_key,
                  s.system_key              as s_key,
                  s.id is not null          as is_s,
                  b.id is not null          as is_bank
           from ledger.v_posting p
                    left join s_acc s on s.id = p.account_id
                        and (p.open_item_key is null or split_part(p.open_item_key, ':', 2) not in
                                                        (select n.provider_code from not_couriers n))
                    left join bank_acc b on b.id = p.account_id
           where p.entity_id = p_entity
             and (p_from is null or p.document_date >= p_from)
             and (p_to is null or p.document_date <= p_to)),
     j as (select j.id,
                  case coalesce(oe.event_type, e.event_type)
                      when 'OrderDelivered' then 'collected'
                      when 'PartialDelivery' then 'collected'
                      when 'RefusalFeeCollected' then 'collected'
                      when 'CashCollected' then 'collected'
                      when 'ExchangeDelivered' then 'exchanges'
                      when 'ReturnPickupRefundPaidByCourier' then 'return_pickups'
                      when 'GoLiveApproved' then 'opening'
                      when 'RemittanceVerified' then 'fees'
                      when 'StatementRevised' then 'fees'
                      when 'WalletStatementVerified' then 'wallet'
                      when 'BankLineMatched' then 'bank'
                      when 'BankMatchReversed' then 'bank'
                      when 'ClaimRecovered' then 'recovery'
                      when 'WriteOffApproved' then 'write_off'
                      else 'other'
                      end as cls
           from ledger.v_journal j
                    left join ledger.v_business_event e on e.id = j.business_event_id
                    left join ledger.v_journal o on o.id = j.reverses_journal_id
                    left join ledger.v_business_event oe on oe.id = o.business_event_id
           where j.entity_id = p_entity
             and j.id in (select p.journal_id from p)),
     pj as (select p.*, j.cls
            from p
                     join j on j.id = p.journal_id),
     bank_j as (select pj.journal_id
                from pj
                where pj.cls = 'bank'
                group by pj.journal_id
                having bool_or(pj.is_s))
select coalesce(sum(amt) filter (where is_s and cls = 'collected'), 0)::bigint,
       coalesce(sum(amt) filter (where is_s and cls = 'exchanges'), 0)::bigint,
       coalesce(sum(amt) filter (where is_s and cls = 'return_pickups'), 0)::bigint,
       coalesce(sum(amt) filter (where is_s and cls = 'opening'), 0)::bigint,
       (-coalesce(sum(amt) filter (where is_s and cls = 'fees'), 0))::bigint,
       coalesce(sum(amt) filter (where is_s and cls in ('bank', 'wallet')), 0)::bigint,
       (coalesce(sum(amt) filter (where cls = 'bank'
           and journal_id in (select bank_j.journal_id from bank_j)
           and (is_bank or (is_s and open_item_key ~ '^REMIT:[^:]+:(CN|CLAIM)-'))), 0)
           - coalesce(sum(amt) filter (where is_s and cls = 'wallet'), 0))::bigint,
       coalesce(sum(amt) filter (where is_s and cls = 'recovery'), 0)::bigint,
       (-coalesce(sum(amt) filter (where cls = 'recovery' and s_key = 'CASH_AT_COURIER'), 0))::bigint,
       (-coalesce(sum(amt) filter (where is_s and cls = 'write_off'), 0))::bigint,
       coalesce(sum(amt) filter (where is_s), 0)::bigint,
       coalesce(sum(amt) filter (where is_s and cls = 'other'), 0)::bigint
from pj
$function$;
