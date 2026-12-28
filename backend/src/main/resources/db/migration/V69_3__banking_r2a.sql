-- V69_3: banking additions of R2a (docs/spec/r2a.md 2.7, 3; r2-integration 3.2). No cash_count table and no new clone
-- step: a cash count is a CASH_COUNT statement of the cash-box money account; the cash balance lives on the account.
-- OPS lane: the bank_line guard (V60) must allow coding on CATEGORIZED lines; clone_banking_bank_line/bank_rule copy
-- the new columns.

alter table banking.money_account
    add column iban                        text   null,
    add column bic                         text   null,
    add column file_format                 text   null,
    add column payment_floor_minor         bigint not null default 0 check (payment_floor_minor >= 0),
    add column first_cheque_number         bigint null check (first_cheque_number > 0),
    add column custodian_user_id           uuid   null references app_user (id),
    add column settled_by_money_account_id uuid   null references banking.money_account (id),
    add column cash_balance_minor          bigint not null default 0,
    add constraint money_account_cash_non_negative check (kind <> 'CASH_BOX' or cash_balance_minor >= 0),
    add constraint money_account_custodian_check check (kind <> 'CASH_BOX' or custodian_user_id is not null),
    add constraint money_account_file_format_check
        check (file_format is null or (kind = 'BANK' and file_format in ('PAIN_001', 'BANK_CSV')));

alter table banking.bank_line drop constraint bank_line_category_check;
alter table banking.bank_line add constraint bank_line_category_check
    check (category in ('BANK_CHARGES', 'OWN_TRANSFER', 'SYSTEM_OF_RECORD', 'CODED', 'CARD_SETTLEMENT',
                        'CASH_WITHDRAWAL'));
alter table banking.bank_line
    add column coding                jsonb   null check (coding is null or jsonb_typeof(coding) = 'object'),
    add column original_amount_minor bigint  null,
    add column original_currency     char(3) null check (original_currency ~ '^[A-Z]{3}$');

alter table banking.bank_rule drop constraint bank_rule_category_check;
alter table banking.bank_rule add constraint bank_rule_category_check
    check (category in ('BANK_CHARGES', 'OWN_TRANSFER', 'SYSTEM_OF_RECORD', 'CODED', 'CARD_SETTLEMENT',
                        'CASH_WITHDRAWAL'));
alter table banking.bank_rule add column coding jsonb null check (coding is null or jsonb_typeof(coding) = 'object');

create or replace view banking.v_money_account with (security_invoker = true) as
select m.id,
       m.tenant_id,
       m.entity_id,
       m.code,
       m.kind,
       m.name,
       m.bank_name,
       m.currency,
       m.iban_last4,
       m.ledger_account_id,
       m.opening_balance_minor,
       m.opening_date,
       m.state,
       m.bank_party_id,
       m.account_ref,
       m.last_statement_id,
       m.last_statement_end_date,
       m.last_closing_balance_minor,
       m.statement_gap_minor,
       m.iban,
       m.bic,
       m.file_format,
       m.payment_floor_minor,
       m.first_cheque_number,
       m.custodian_user_id,
       m.settled_by_money_account_id,
       case when m.kind = 'CASH_BOX' then m.cash_balance_minor end as cash_balance_minor
from banking.money_account m;

create or replace view banking.v_bank_line with (security_invoker = true) as
select l.id,
       l.tenant_id,
       l.entity_id,
       l.money_account_id,
       l.statement_id,
       l.statement_line_id,
       l.value_date,
       l.booking_date,
       l.amount_minor,
       l.currency,
       l.narration,
       l.narration_normalized,
       l.reference,
       l.state,
       l.category,
       l.match_group_id,
       l.line_no,
       l.reference_normalized,
       l.bank_reference,
       l.transaction_code,
       l.category_reference,
       l.bank_rule_id,
       l.bank_rule_version,
       l.categorized_at,
       l.original_amount_minor,
       l.original_currency,
       l.coding
from banking.bank_line l;

-- Cash counts: CASH_COUNT statements of a cash-box account (intake sets account_ref = the money account code and keeps
-- countedMinor / countedAt in computed_totals); book and variance live in the CASH_VARIANCE request's payload.
create view banking.v_cash_count with (security_invoker = true) as
select s.tenant_id,
       s.entity_id,
       s.id                                                            as statement_id,
       s.statement_ref                                                 as number,
       m.id                                                            as money_account_id,
       (s.computed_totals ->> 'countedAt')::timestamptz                as counted_at,
       s.statement_date                                                as counted_on,
       coalesce((s.computed_totals ->> 'countedMinor')::bigint, s.computed_net_minor) as counted_minor,
       coalesce((r.payload ->> 'bookMinor')::bigint,
                (s.computed_totals ->> 'countedMinor')::bigint, s.computed_net_minor) as book_minor,
       coalesce((r.payload ->> 'varianceMinor')::bigint, 0)            as variance_minor,
       case
           when r.id is null then 'BALANCED'
           when r.state = 'APPROVED' then 'VARIANCE_APPROVED'
           when r.state in ('REJECTED', 'CANCELLED', 'RETURNED') then 'VARIANCE_REJECTED'
           else 'VARIANCE_PENDING'
           end                                                         as state,
       r.id                                                            as approval_request_id,
       f.uploaded_by                                                   as counted_by
from intake.v_statement s
         join banking.money_account m on m.entity_id = s.entity_id and m.code = s.account_ref and m.kind = 'CASH_BOX'
         left join intake.v_import_file f on f.id = s.import_file_id
         left join lateral (select ar.id, ar.state, ar.payload
                            from public.v_approval_request ar
                            where ar.subject_type = 'CASH_VARIANCE'
                              and ar.subject_id = s.id
                            order by ar.created_at desc
                            limit 1) r on true
where s.kind = 'CASH_COUNT';
comment on view banking.v_cash_count is 'R2a: cash counts of cash boxes (screen 30), derived state.';

create or replace function clone_banking_money_account(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    -- settled_by_money_account_id points inside the same table: insert without it, then restore the links
    insert into banking.money_account (id, tenant_id, entity_id, code, kind, name, bank_party_id, bank_name, currency,
                                       iban_last4, account_ref, ledger_account_id, opening_balance_minor, opening_date,
                                       state, last_statement_id, last_statement_end_date, last_closing_balance_minor,
                                       statement_gap_minor, version, created_at, iban, bic, file_format,
                                       payment_floor_minor, first_cheque_number, custodian_user_id, cash_balance_minor)
    select remap_id(m.id, target), target, remap_id(m.entity_id, target), m.code, m.kind, m.name,
           remap_id(m.bank_party_id, target), m.bank_name, m.currency, m.iban_last4, m.account_ref,
           remap_id(m.ledger_account_id, target), m.opening_balance_minor, m.opening_date, m.state,
           remap_id(m.last_statement_id, target), m.last_statement_end_date, m.last_closing_balance_minor,
           m.statement_gap_minor, m.version, m.created_at, m.iban, m.bic, m.file_format, m.payment_floor_minor,
           m.first_cheque_number, remap_id(m.custodian_user_id, target), m.cash_balance_minor
    from banking.money_account m
    where m.tenant_id = seed;
    update banking.money_account t
    set settled_by_money_account_id = remap_id(m.settled_by_money_account_id, target)
    from banking.money_account m
    where m.tenant_id = seed
      and m.settled_by_money_account_id is not null
      and t.id = remap_id(m.id, target);
end
$fn$;

-- Views are read-only for the application (schema default privileges would grant writes on new views).
do $views$
declare
    v text;
begin
    for v in select format('%I.%I', schemaname, viewname) from pg_views where schemaname = 'banking'
        loop
            execute format('revoke insert, update, delete, truncate on %s from mizan_app', v);
        end loop;
end
$views$;
