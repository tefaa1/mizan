-- V49_3: oracle method COMPUTED for internal statements (cash counts, payroll) whose declared total is the sum of their
-- lines (docs/spec/r2a.md 2.8). R1's kind CHECKs already list the 15 PRODUCT kinds. v_statement appends the header
-- totals so banking.v_cash_count can read the counted total (computed_totals.countedMinor).

alter table intake.import_template drop constraint import_template_preview_oracle_method_check;
alter table intake.import_template add constraint import_template_preview_oracle_method_check
    check (preview_oracle_method in ('SUMMARY_TOTALS', 'BANK_CREDIT_AND_COUNT', 'ROW_IDENTITY', 'GOLIVE_TIE_OUT',
                                     'COMPUTED'));
alter table intake.import_file drop constraint import_file_oracle_method_check;
alter table intake.import_file add constraint import_file_oracle_method_check
    check (oracle_method in ('SUMMARY_TOTALS', 'BANK_CREDIT_AND_COUNT', 'ROW_IDENTITY', 'GOLIVE_TIE_OUT', 'COMPUTED'));
alter table intake.statement drop constraint statement_oracle_method_check;
alter table intake.statement add constraint statement_oracle_method_check
    check (oracle_method in ('SUMMARY_TOTALS', 'BANK_CREDIT_AND_COUNT', 'ROW_IDENTITY', 'GOLIVE_TIE_OUT', 'COMPUTED'));

create or replace view intake.v_statement with (security_invoker = true) as
select s.id,
       s.tenant_id,
       s.entity_id,
       s.import_file_id,
       s.kind,
       s.counterparty_party_id,
       s.statement_ref,
       s.statement_key,
       s.period_start,
       s.period_end,
       s.statement_date,
       s.revision,
       s.supersedes_statement_id,
       s.state,
       s.oracle_method,
       s.currency,
       s.opening_balance_minor,
       s.closing_balance_minor,
       s.declared_net_minor,
       s.computed_net_minor,
       s.line_count,
       s.account_ref,
       s.lines_hash,
       s.published_at,
       s.declared_totals,
       s.computed_totals
from intake.statement s
where s.state not in ('PENDING', 'REJECTED');
