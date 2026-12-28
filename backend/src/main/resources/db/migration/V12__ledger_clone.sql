-- V12: sandbox clone steps of the ledger tables (platform_clone_tenant runs them in ordinal order as the owner;
-- docs/spec/platform.md, PRODUCT 8.1). Ids are remapped with remap_id(old, target); every foreign key is remapped the
-- same way, so references stay inside the clone.
--
-- Order matters because the posting invariants (V13, statement-level triggers) stay active during a clone:
--   1000 accounts; 1010 periods, inserted OPEN; 1020 FX rates; 1030 business events; 1040 journals (one statement, so
--   generation and reversal checks see every journal); 1050 postings (one statement, so the balance trigger sees whole
--   journals and the closed-period trigger sees OPEN periods); 1060 open items and 1070 frozen period balances (plain
--   copies: both are projections of the postings); 1080 each period's real status restored. No trigger is relaxed.
-- Not cloned: nothing; every ledger table belongs to the tenant's books.

create or replace function clone_ledger_account(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    insert into ledger.account (id, tenant_id, entity_id, code, system_key, name_en, name_ar, type, normal_side,
                                is_control, parent_id, is_postable, currency, exportable, is_active, version, created_at)
    select remap_id(a.id, target), target, remap_id(a.entity_id, target), a.code, a.system_key, a.name_en, a.name_ar,
           a.type, a.normal_side, a.is_control, remap_id(a.parent_id, target), a.is_postable, a.currency, a.exportable,
           a.is_active, a.version, a.created_at
    from ledger.account a
    where a.tenant_id = seed;
end
$fn$;

create or replace function clone_ledger_fiscal_period(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    -- every period starts OPEN so postings can be copied; clone_ledger_period_status restores the real status
    insert into ledger.fiscal_period (id, tenant_id, entity_id, code, kind, fiscal_year, start_date, end_date, status,
                                      soft_closed_at, soft_closed_by, closed_at, closed_by, reopened_at, reopened_by,
                                      close_count, version, created_at)
    select remap_id(p.id, target), target, remap_id(p.entity_id, target), p.code, p.kind, p.fiscal_year, p.start_date,
           p.end_date, 'OPEN', p.soft_closed_at, remap_id(p.soft_closed_by, target), p.closed_at,
           remap_id(p.closed_by, target), p.reopened_at, remap_id(p.reopened_by, target), p.close_count, p.version,
           p.created_at
    from ledger.fiscal_period p
    where p.tenant_id = seed;
end
$fn$;

create or replace function clone_ledger_fx_rate(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    insert into ledger.fx_rate (id, tenant_id, base_currency, quote_currency, rate_date, kind, rate, source, created_at)
    select remap_id(r.id, target), target, r.base_currency, r.quote_currency, r.rate_date, r.kind, r.rate, r.source,
           r.created_at
    from ledger.fx_rate r
    where r.tenant_id = seed;
end
$fn$;

-- Remaps every UUID-shaped string inside a JSON value with remap_id (helper of the business event clone). Business event
-- payloads and keys carry ids of rows of other modules (shipments, statements, match groups, parties, ledger accounts);
-- their clone steps remap those rows with the same function, so the remapped payload points at the sandbox's rows. This
-- keeps producer retries idempotent in a sandbox ('OrderDelivered:<sandbox shipment id>' finds the cloned event) and
-- lets the rules resolve references (BankMatchReversed -> 'BankLineMatched:<match group id>', ledgerAccountId).
create or replace function ledger_clone_remap_json(value jsonb, target uuid) returns jsonb
    language plpgsql
    immutable
    set search_path = public, pg_temp
as
$fn$
declare
    text_value text;
begin
    case jsonb_typeof(value)
        when 'object' then
            return coalesce((select jsonb_object_agg(e.key, ledger_clone_remap_json(e.value, target))
                             from jsonb_each(value) e), '{}'::jsonb);
        when 'array' then
            return coalesce((select jsonb_agg(ledger_clone_remap_json(e.value, target) order by e.ordinality)
                             from jsonb_array_elements(value) with ordinality as e(value, ordinality)), '[]'::jsonb);
        when 'string' then
            text_value := value #>> '{}';
            if text_value ~* '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$' then
                return to_jsonb(remap_id(text_value::uuid, target)::text);
            elsif text_value ~* '^[A-Z][A-Z_]*:[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$'
                and text_value not like 'DOC:%' then -- a key such as BILL:{id}; DOC keys are not made of a row's id
                return to_jsonb(ledger_clone_remap_key(text_value, target));
            end if;
            return value;
        else
            return value;
        end case;
end
$fn$;

-- Remaps the id part of an event key ('OrderDelivered:<uuid>'); keys whose value is not a UUID are kept.
create or replace function ledger_clone_remap_key(event_key text, target uuid) returns text
    language sql
    immutable
    set search_path = public, pg_temp
as
$fn$
select case
           when substr(event_key, strpos(event_key, ':') + 1)
               ~* '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$'
               then split_part(event_key, ':', 1) || ':'
               || remap_id(substr(event_key, strpos(event_key, ':') + 1)::uuid, target)::text
           else event_key
           end
$fn$;

create or replace function clone_ledger_business_event(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    insert into ledger.business_event (id, tenant_id, entity_id, event_type, event_key, document_date, source_module,
                                       source_type, source_id, payload, status, attempts, last_error, posted_at,
                                       created_at)
    select remap_id(e.id, target), target, remap_id(e.entity_id, target), e.event_type,
           ledger_clone_remap_key(e.event_key, target), e.document_date, e.source_module, e.source_type,
           remap_id(e.source_id, target), ledger_clone_remap_json(e.payload, target), e.status, e.attempts,
           e.last_error, e.posted_at, e.created_at
    from ledger.business_event e
    where e.tenant_id = seed;
end
$fn$;

create or replace function clone_ledger_journal(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    insert into ledger.journal (id, tenant_id, entity_id, period_id, document_date, late, original_period_id, kind,
                                source_module, source_type, source_id, business_event_id, generation,
                                reverses_journal_id, ruleset_id, ruleset_version, rule_id, description, number,
                                number_year, number_seq, numbered_at, posted_by, created_at)
    select remap_id(j.id, target), target, remap_id(j.entity_id, target), remap_id(j.period_id, target),
           j.document_date, j.late, remap_id(j.original_period_id, target), j.kind, j.source_module, j.source_type,
           remap_id(j.source_id, target), remap_id(j.business_event_id, target), j.generation,
           remap_id(j.reverses_journal_id, target), remap_id(j.ruleset_id, target), j.ruleset_version, j.rule_id,
           j.description, j.number, j.number_year, j.number_seq, j.numbered_at, remap_id(j.posted_by, target),
           j.created_at
    from ledger.journal j
    where j.tenant_id = seed;
end
$fn$;

create or replace function clone_ledger_posting(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    -- one statement: the statement-level balance trigger checks whole journals
    insert into ledger.posting (id, tenant_id, entity_id, journal_id, line_no, account_id, txn_currency,
                                txn_amount_minor, functional_amount_minor, fx_rate_id, open_item_key, party_id,
                                line_kind, tax_code, memo, document_date, period_id, created_at)
    select remap_id(p.id, target), target, remap_id(p.entity_id, target), remap_id(p.journal_id, target), p.line_no,
           remap_id(p.account_id, target), p.txn_currency, p.txn_amount_minor, p.functional_amount_minor,
           remap_id(p.fx_rate_id, target), ledger_clone_remap_key(p.open_item_key, target), remap_id(p.party_id, target), p.line_kind, p.tax_code,
           p.memo, p.document_date, remap_id(p.period_id, target), p.created_at
    from ledger.posting p
    where p.tenant_id = seed;
end
$fn$;

create or replace function clone_ledger_open_item(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    insert into ledger.open_item (id, tenant_id, entity_id, account_id, item_key, side, currency, balance_minor,
                                  functional_balance_minor, original_minor, party_id, opened_on, last_movement_on,
                                  closed_on, posting_count, version, created_at)
    select remap_id(o.id, target), target, remap_id(o.entity_id, target), remap_id(o.account_id, target),
           ledger_clone_remap_key(o.item_key, target), -- BILL:{id}, REFUND:{order id} ... name rows of the tenant
           o.side, o.currency, o.balance_minor, o.functional_balance_minor, o.original_minor,
           remap_id(o.party_id, target), o.opened_on, o.last_movement_on, o.closed_on, o.posting_count, o.version,
           o.created_at
    from ledger.open_item o
    where o.tenant_id = seed;
end
$fn$;

create or replace function clone_ledger_period_balance(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    insert into ledger.period_balance (id, tenant_id, entity_id, period_id, account_id, txn_currency, txn_debit_minor,
                                       txn_credit_minor, debit_minor, credit_minor, posting_count, computed_at)
    select remap_id(b.id, target), target, remap_id(b.entity_id, target), remap_id(b.period_id, target),
           remap_id(b.account_id, target), b.txn_currency, b.txn_debit_minor, b.txn_credit_minor, b.debit_minor,
           b.credit_minor, b.posting_count, b.computed_at
    from ledger.period_balance b
    where b.tenant_id = seed;
end
$fn$;

create or replace function clone_ledger_period_status(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    update ledger.fiscal_period t
    set status = s.status
    from ledger.fiscal_period s
    where s.tenant_id = seed
      and s.status <> 'OPEN'
      and t.tenant_id = target
      and t.id = remap_id(s.id, target);
end
$fn$;

revoke execute on function ledger_clone_remap_json(jsonb, uuid) from public;
revoke execute on function ledger_clone_remap_key(text, uuid) from public;
revoke execute on function clone_ledger_account(uuid, uuid) from public;
revoke execute on function clone_ledger_fiscal_period(uuid, uuid) from public;
revoke execute on function clone_ledger_fx_rate(uuid, uuid) from public;
revoke execute on function clone_ledger_business_event(uuid, uuid) from public;
revoke execute on function clone_ledger_journal(uuid, uuid) from public;
revoke execute on function clone_ledger_posting(uuid, uuid) from public;
revoke execute on function clone_ledger_open_item(uuid, uuid) from public;
revoke execute on function clone_ledger_period_balance(uuid, uuid) from public;
revoke execute on function clone_ledger_period_status(uuid, uuid) from public;

insert into tenant_clone_step (ordinal, module, clone_fn)
values (1000, 'ledger', 'clone_ledger_account'),
       (1010, 'ledger', 'clone_ledger_fiscal_period'),
       (1020, 'ledger', 'clone_ledger_fx_rate'),
       (1030, 'ledger', 'clone_ledger_business_event'),
       (1040, 'ledger', 'clone_ledger_journal'),
       (1050, 'ledger', 'clone_ledger_posting'),
       (1060, 'ledger', 'clone_ledger_open_item'),
       (1070, 'ledger', 'clone_ledger_period_balance'),
       (1080, 'ledger', 'clone_ledger_period_status');
