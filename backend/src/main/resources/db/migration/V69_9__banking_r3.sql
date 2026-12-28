-- V69_9: banking lane, R3 (docs/spec/r3.md 5.6, r2-integration 3.2). The latest match suggestion of a bank line as one
-- typed JSON column (Java record banking.BankLineAiSuggestion); the history is ai.ai_trace_event. match_group needs no
-- change: actor_kind 'AI' and strategy 'AI_SUGGESTION' exist since V60. The seed has no suggestion, so the clone step of
-- bank_line stays as it is.
alter table banking.bank_line
    add column ai_suggestion jsonb null,
    add constraint bank_line_ai_suggestion_check check (
        ai_suggestion is null
        or (jsonb_typeof(ai_suggestion) = 'object'
            and coalesce(ai_suggestion ->> 'state', '') in ('VALID', 'REJECTED', 'NONE', 'FALLBACK', 'SUPERSEDED')
            and coalesce(ai_suggestion ->> 'matchType', '')
                in ('NARRATION_REFERENCES_BATCH', 'COUNTERPARTY_ALIAS', 'NONE')
            and ai_suggestion ? 'correlationId'));
comment on column banking.bank_line.ai_suggestion is
    'Latest suggestion run: state (VALID, REJECTED, NONE, FALLBACK, SUPERSEDED), matchType, correlationId, aiCallId, '
    'provenance, verbatim evidence quotes, Java''s explanation and validator verdict. Never a booking.';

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
       l.coding,
       l.ai_suggestion
from banking.bank_line l;

create or replace view banking.v_match_group with (security_invoker = true) as
select g.id,
       g.tenant_id,
       g.entity_id,
       g.state,
       g.actor_kind,
       g.strategy,
       g.rule_version,
       g.ambiguous,
       g.proposed_by,
       g.approved_by,
       g.proposed_at,
       g.approved_at,
       g.amount_minor,
       g.difference_minor,
       g.money_account_id,
       g.currency,
       g.value_date,
       g.allocated_minor,
       g.difference_account_key,
       g.tolerance_minor,
       g.search_complete,
       g.approval_request_id,
       g.rejected_by,
       g.rejected_at,
       g.reversed_by,
       g.reversed_at,
       g.claimed_by,
       g.claim_expires_at,
       g.version,
       case when g.actor_kind = 'AI' then g.evidence end as ai_evidence
from banking.match_group g;
