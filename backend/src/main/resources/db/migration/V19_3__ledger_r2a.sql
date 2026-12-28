-- V19_3: ledger additions of R2a (docs/spec/r2a.md 2.9, 2.3; r2-integration 1.2).
-- R1 already carries posting.party_id, posting.document_date, open_item.functional_balance_minor and the matching view
-- columns (V10, V11), so this file only adds the party index, the portal fences and the party statement function.

create index posting_party_idx on ledger.posting (tenant_id, party_id, open_item_key) where party_id is not null;

-- Portal: a supplier or employee reads its own AP and advance postings (a line manager also the direct reports'),
-- and the chart as reference data. Everything else in ledger stays DENY (V9_3).
select platform_enable_portal_fence('ledger.posting', 'party_id', null, true);
select platform_enable_portal_fence('ledger.open_item', 'party_id', null, true);
select platform_enable_portal_reference('ledger.account');

-- Statement of account of one party (portal Q3 view=statement, reporting statement-of-account for SUPPLIER and
-- EMPLOYEE parties): one OPENING row per (entity, currency) with the sum before p_from, then every posting of the party
-- in [p_from, p_to] whose key prefix is in p_prefixes, ordered by document_date, posting_id. Reads only fenced or
-- REFERENCE tables, so a portal session gets only its own party.
create function ledger.fn_party_statement(p_party uuid, p_from date, p_to date, p_prefixes text[])
    returns table
            (
                entity_id     uuid,
                row_kind      text,
                document_date date,
                posting_id    uuid,
                open_item_key text,
                key_prefix    text,
                account_code  text,
                txn_currency  char(3),
                debit_minor   bigint,
                credit_minor  bigint
            )
    language sql
    stable
    security invoker
as
$fn$
with lines as (select p.entity_id,
                      p.document_date,
                      p.id                               as posting_id,
                      p.open_item_key,
                      split_part(p.open_item_key, ':', 1) as key_prefix,
                      a.code                             as account_code,
                      p.txn_currency::char(3)            as txn_currency,
                      greatest(p.txn_amount_minor, 0)    as debit_minor,
                      greatest(-p.txn_amount_minor, 0)   as credit_minor
               from ledger.posting p
                        join ledger.account a on a.id = p.account_id
               where p.party_id = p_party
                 and p.open_item_key is not null
                 and split_part(p.open_item_key, ':', 1) = any (p_prefixes)
                 and p.document_date <= p_to)
select x.entity_id, x.row_kind, x.document_date, x.posting_id, x.open_item_key, x.key_prefix, x.account_code,
       x.txn_currency, x.debit_minor, x.credit_minor
from (select l.entity_id,
             'OPENING'::text           as row_kind,
             p_from                    as document_date,
             null::uuid                as posting_id,
             null::text                as open_item_key,
             null::text                as key_prefix,
             null::text                as account_code,
             l.txn_currency,
             sum(l.debit_minor)::bigint  as debit_minor,
             sum(l.credit_minor)::bigint as credit_minor,
             0                         as ord
      from lines l
      where l.document_date < p_from
      group by l.entity_id, l.txn_currency
      union all
      select l.entity_id, 'MOVEMENT', l.document_date, l.posting_id, l.open_item_key, l.key_prefix, l.account_code,
             l.txn_currency, l.debit_minor, l.credit_minor, 1
      from lines l
      where l.document_date >= p_from) x
order by x.ord, x.document_date, x.posting_id
$fn$;
comment on function ledger.fn_party_statement(uuid, date, date, text[]) is
    'R2a: statement of account of a supplier or employee party (opening per entity and currency, then movements).';
