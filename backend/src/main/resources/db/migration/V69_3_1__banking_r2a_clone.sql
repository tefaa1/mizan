-- V69_3_1: OPS lane, r2a 2.7. The guards freeze the R2a columns (original amount and currency with the statement
-- snapshot; coding with the categorization; a rule version coding); the clone functions copy them (same names, same
-- tenant_clone_step rows).

create or replace function banking.bank_line_guard() returns trigger
    language plpgsql
    set search_path = pg_catalog, pg_temp
as
$fn$
begin
    if (new.id, new.tenant_id, new.entity_id, new.money_account_id, new.statement_id, new.statement_line_id,
        new.line_no, new.booking_date, new.value_date, new.amount_minor, new.currency, new.narration,
        new.narration_normalized, new.reference, new.reference_normalized, new.bank_reference, new.transaction_code,
        new.created_at, new.original_amount_minor, new.original_currency)
        is distinct from
       (old.id, old.tenant_id, old.entity_id, old.money_account_id, old.statement_id, old.statement_line_id,
        old.line_no, old.booking_date, old.value_date, old.amount_minor, old.currency, old.narration,
        old.narration_normalized, old.reference, old.reference_normalized, old.bank_reference, old.transaction_code,
        old.created_at, old.original_amount_minor, old.original_currency) then
        raise exception 'bank line % is a statement snapshot and cannot change', old.id using errcode = 'MZ008';
    end if;
    if old.state = 'CATEGORIZED'
        and (new.state, new.category, new.category_reference, new.bank_rule_id, new.bank_rule_version,
             new.categorized_by, new.categorized_at, new.coding)
            is distinct from
            (old.state, old.category, old.category_reference, old.bank_rule_id, old.bank_rule_version,
             old.categorized_by, old.categorized_at, old.coding) then
        raise exception 'bank line % is categorized', old.id using errcode = 'MZ008';
    end if;
    if new.state <> old.state and not (
        (old.state = 'UNMATCHED' and new.state in ('PROPOSED', 'CATEGORIZED'))
        or (old.state = 'PROPOSED' and new.state in ('MATCHED', 'UNMATCHED'))
        or (old.state = 'MATCHED' and new.state in ('RECONCILED', 'UNMATCHED'))) then
        raise exception 'bank line % cannot move from % to %', old.id, old.state, new.state
            using errcode = '23514', constraint = 'bank_line_transition_check', table = 'bank_line',
                schema = 'banking';
    end if;
    return new;
end
$fn$;

create or replace function banking.bank_rule_guard() returns trigger
    language plpgsql
    set search_path = pg_catalog, pg_temp
as
$fn$
begin
    if (new.id, new.tenant_id, new.entity_id, new.code, new.rule_version, new.name, new.priority, new.money_account_id,
        new.direction, new.narration_any, new.reference_prefix, new.amount_min_minor, new.amount_max_minor,
        new.category, new.transfer_reference_prefix, new.created_by, new.created_at, new.coding)
        is distinct from
       (old.id, old.tenant_id, old.entity_id, old.code, old.rule_version, old.name, old.priority, old.money_account_id,
        old.direction, old.narration_any, old.reference_prefix, old.amount_min_minor, old.amount_max_minor,
        old.category, old.transfer_reference_prefix, old.created_by, old.created_at, old.coding) then
        raise exception 'bank rule % version % is immutable; create a new version', old.code, old.rule_version
            using errcode = 'MZ008';
    end if;
    if new.state <> old.state and not (
        (old.state = 'DRAFT' and new.state = 'ACTIVE')
        or (old.state = 'ACTIVE' and new.state in ('SUPERSEDED', 'RETIRED'))) then
        raise exception 'bank rule % cannot move from % to %', old.id, old.state, new.state
            using errcode = '23514', constraint = 'bank_rule_transition_check', table = 'bank_rule',
                schema = 'banking';
    end if;
    return new;
end
$fn$;

create or replace function clone_banking_money_account(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    insert into banking.money_account (id, tenant_id, entity_id, code, kind, name, bank_party_id, bank_name, currency,
                                       iban_last4, account_ref, ledger_account_id, opening_balance_minor, opening_date,
                                       state, last_statement_id, last_statement_end_date, last_closing_balance_minor,
                                       statement_gap_minor, version, created_at, iban, bic, file_format,
                                       payment_floor_minor, first_cheque_number, custodian_user_id,
                                       settled_by_money_account_id, cash_balance_minor)
    select remap_id(m.id, target), target, remap_id(m.entity_id, target), m.code, m.kind, m.name,
           remap_id(m.bank_party_id, target), m.bank_name, m.currency, m.iban_last4, m.account_ref,
           remap_id(m.ledger_account_id, target), m.opening_balance_minor, m.opening_date, m.state,
           remap_id(m.last_statement_id, target), m.last_statement_end_date, m.last_closing_balance_minor,
           m.statement_gap_minor, m.version, m.created_at, m.iban, m.bic, m.file_format, m.payment_floor_minor,
           m.first_cheque_number, remap_id(m.custodian_user_id, target), remap_id(m.settled_by_money_account_id, target),
           m.cash_balance_minor
    from banking.money_account m
    where m.tenant_id = seed;
end
$fn$;

create or replace function clone_banking_bank_rule(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    insert into banking.bank_rule (id, tenant_id, entity_id, code, rule_version, name, state, priority,
                                   money_account_id, direction, narration_any, reference_prefix, amount_min_minor,
                                   amount_max_minor, category, transfer_reference_prefix, created_by, activated_by,
                                   activated_at, superseded_at, version, created_at, coding)
    select remap_id(r.id, target), target, remap_id(r.entity_id, target), r.code, r.rule_version, r.name, r.state,
           r.priority, remap_id(r.money_account_id, target), r.direction, r.narration_any, r.reference_prefix,
           r.amount_min_minor, r.amount_max_minor, r.category, r.transfer_reference_prefix,
           remap_id(r.created_by, target), remap_id(r.activated_by, target), r.activated_at, r.superseded_at,
           r.version, r.created_at, r.coding
    from banking.bank_rule r
    where r.tenant_id = seed;
end
$fn$;

create or replace function clone_banking_bank_line(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    insert into banking.bank_line (id, tenant_id, entity_id, money_account_id, statement_id, statement_line_id, line_no,
                                   booking_date, value_date, amount_minor, currency, narration, narration_normalized,
                                   reference, reference_normalized, bank_reference, transaction_code, state, category,
                                   category_reference, bank_rule_id, bank_rule_version, categorized_by, categorized_at,
                                   match_group_id, auto_match_at, version, created_at, coding,
                                   original_amount_minor, original_currency)
    select remap_id(l.id, target), target, remap_id(l.entity_id, target), remap_id(l.money_account_id, target),
           remap_id(l.statement_id, target), remap_id(l.statement_line_id, target), l.line_no, l.booking_date,
           l.value_date, l.amount_minor, l.currency, l.narration, l.narration_normalized, l.reference,
           l.reference_normalized, l.bank_reference, l.transaction_code, l.state, l.category, l.category_reference,
           remap_id(l.bank_rule_id, target), l.bank_rule_version, remap_id(l.categorized_by, target), l.categorized_at,
           remap_id(l.match_group_id, target), l.auto_match_at, l.version, l.created_at, l.coding,
           l.original_amount_minor, l.original_currency
    from banking.bank_line l
    where l.tenant_id = seed;
end
$fn$;
