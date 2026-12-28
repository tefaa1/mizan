-- Ledger invariants (ADR-001, ADR-002, ADR-004, ADR-011; docs/spec/ledger.md section 7) and the journal numbering
-- function (section 10.1).
--
--   * ledger.trg_posting_after_insert: statement-level AFTER INSERT over the transition table of ledger.posting:
--     immutable journals (MZ008), both balance rules (MZ002), closed periods (MZ001), account rules and the
--     functional-currency rule (check_violation with the rule as constraint name).
--   * ledger.trg_journal_after_insert: statement-level AFTER INSERT over the transition table of ledger.journal:
--     reversal of a reversal (MZ006), generation n + 1 only after generation n is reversed (MZ005).
--   * ledger.trg_journal_number_guard: row-level BEFORE UPDATE of the number columns: a journal is numbered once (MZ008).
--   * ledger.fn_number_journals(entity, numbered_at): gapless numbers per entity and fiscal year (the only writer of the
--     number columns; the numbering job calls it under the entity's exclusive advisory lock).
--
-- Every function is plpgsql, SECURITY INVOKER, with a fixed search_path. Being statement-level, the insert triggers see
-- whole journals: the posting service writes a batch of journals and their lines in one statement, and the sandbox
-- clone copies all journals, then all postings, in one statement each (D2).

create or replace function ledger.trg_posting_after_insert() returns trigger
    language plpgsql
    security invoker
    set search_path = ledger, public, pg_temp
as
$fn$
declare
    v_journal uuid;
    v_period  uuid;
    v_rule    text;
begin
    -- 1. Immutable journals (MZ008): all lines of a journal arrive in one statement.
    select n.journal_id
    into v_journal
    from (select r.journal_id, count(*) as cnt from new_rows r group by r.journal_id) n
             cross join lateral (select count(*) as total from ledger.posting p where p.journal_id = n.journal_id) t
    where t.total <> n.cnt
    limit 1;
    if found then
        raise exception 'journal lines are immutable: journal % already has lines', v_journal
            using errcode = 'MZ008', detail = json_build_object('journalId', v_journal)::text;
    end if;

    -- 2. Balance (MZ002): zero in the functional currency and zero per transaction currency.
    select x.journal_id
    into v_journal
    from (select r.journal_id
          from new_rows r
          group by r.journal_id
          having sum(r.functional_amount_minor) <> 0
          union all
          select r.journal_id
          from new_rows r
          group by r.journal_id, r.txn_currency
          having sum(r.txn_amount_minor) <> 0) x
    limit 1;
    if found then
        raise exception 'journal % does not balance', v_journal
            using errcode = 'MZ002', detail = json_build_object('journalId', v_journal)::text;
    end if;

    -- 3. The period accepts the journal (MZ001). The periods are locked first, so a concurrent close (FOR UPDATE)
    --    either waits for this transaction or is seen by it.
    perform 1
    from ledger.fiscal_period fp
    where fp.id in (select distinct r.period_id from new_rows r)
    order by fp.id
    for share;
    select fp.id
    into v_period
    from (select distinct r.journal_id, r.period_id from new_rows r) n
             join ledger.fiscal_period fp on fp.id = n.period_id
             join ledger.journal j on j.id = n.journal_id
    where fp.status = 'CLOSED'
       or (fp.status = 'SOFT_CLOSED' and j.kind <> 'ADJUSTMENT')
    limit 1;
    if found then
        raise exception 'period % does not accept the journal', v_period
            using errcode = 'MZ001', detail = json_build_object('periodId', v_period)::text;
    end if;

    -- 4. Account rules (backstops: the posting service validates first).
    select case
               when not a.is_postable then 'posting_account_header'
               when a.is_control and r.open_item_key is null then 'posting_control_account_key'
               when not a.is_control and r.open_item_key is not null then 'posting_key_on_plain_account'
               else 'posting_account_currency'
               end
    into v_rule
    from new_rows r
             join ledger.account a on a.id = r.account_id
    where not a.is_postable
       or (a.is_control and r.open_item_key is null)
       or (not a.is_control and r.open_item_key is not null)
       or (a.currency is not null and a.currency <> r.txn_currency)
    limit 1;
    if found then
        raise exception 'posting violates %', v_rule
            using errcode = 'check_violation', constraint = v_rule, table = 'posting', schema = 'ledger';
    end if;

    -- 5. Functional currency (ADR-002): a line in the entity's functional currency carries the same amount twice.
    select r.journal_id
    into v_journal
    from new_rows r
             join public.legal_entity le on le.id = r.entity_id
    where r.txn_currency = le.functional_currency
      and r.txn_amount_minor <> r.functional_amount_minor
    limit 1;
    if found then
        raise exception 'journal % has a functional-currency line with two different amounts', v_journal
            using errcode = 'check_violation', constraint = 'posting_functional_currency', table = 'posting',
                schema = 'ledger';
    end if;

    return null;
end
$fn$;

create trigger posting_after_insert
    after insert
    on ledger.posting
    referencing new table as new_rows
    for each statement
execute function ledger.trg_posting_after_insert();

create or replace function ledger.trg_journal_after_insert() returns trigger
    language plpgsql
    security invoker
    set search_path = ledger, public, pg_temp
as
$fn$
declare
    v_journal uuid;
    v_event   uuid;
begin
    -- 1. A reversal is never reversed (MZ006). Reversing a journal twice fails on journal_reverses_journal_id_key.
    select n.reverses_journal_id
    into v_journal
    from new_rows n
             join ledger.journal t on t.id = n.reverses_journal_id
    where t.kind = 'REVERSAL'
    limit 1;
    if found then
        raise exception 'journal % is a reversal and cannot be reversed', v_journal
            using errcode = 'MZ006', detail = json_build_object('journalId', v_journal)::text;
    end if;

    -- 2. Generations (MZ005): generation n + 1 only when generation n exists and is reversed.
    select n.business_event_id
    into v_event
    from new_rows n
    where n.generation > 1
      and not exists (select 1
                      from ledger.journal prev
                               join ledger.journal rev on rev.reverses_journal_id = prev.id
                      where prev.business_event_id = n.business_event_id
                        and prev.generation = n.generation - 1)
    limit 1;
    if found then
        raise exception 'business event % has no reversed journal of the previous generation', v_event
            using errcode = 'MZ005', detail = json_build_object('businessEventId', v_event)::text;
    end if;

    return null;
end
$fn$;

create trigger journal_after_insert
    after insert
    on ledger.journal
    referencing new table as new_rows
    for each statement
execute function ledger.trg_journal_after_insert();

create or replace function ledger.trg_journal_number_guard() returns trigger
    language plpgsql
    security invoker
    set search_path = ledger, public, pg_temp
as
$fn$
begin
    if old.number is not null then
        raise exception 'journal % is already numbered %', old.id, old.number
            using errcode = 'MZ008', detail = json_build_object('journalId', old.id)::text;
    end if;
    return new;
end
$fn$;

create trigger journal_number_guard
    before update of number, number_year, number_seq, numbered_at
    on ledger.journal
    for each row
execute function ledger.trg_journal_number_guard();

-- Numbers the entity's unnumbered journals: per fiscal year of the booking period, from the year's highest number + 1,
-- in (created_at, id) order. '{entityCode}-{yyyy}-{seq}', seq at least 6 digits wide. Returns the count. The caller
-- holds the entity's exclusive numbering lock (posters hold it shared until commit), so every journal it sees is
-- committed and the numbers stay gapless.
create or replace function ledger.fn_number_journals(p_entity uuid, p_numbered_at timestamptz) returns integer
    language plpgsql
    security invoker
    set search_path = ledger, public, pg_temp
as
$fn$
declare
    n integer;
begin
    with todo as (select j.id,
                         fp.fiscal_year                                                                as yr,
                         row_number() over (partition by fp.fiscal_year order by j.created_at, j.id) as rn
                  from ledger.journal j
                           join ledger.fiscal_period fp on fp.id = j.period_id
                  where j.entity_id = p_entity
                    and j.number is null),
         high as (select y.yr,
                         coalesce((select max(j.number_seq)
                                   from ledger.journal j
                                   where j.entity_id = p_entity
                                     and j.number_year = y.yr), 0) as seq
                  from (select distinct t.yr from todo t) y)
    update ledger.journal j
    set number      = le.code || '-' || t.yr || '-'
        || lpad((h.seq + t.rn)::text, greatest(6, length((h.seq + t.rn)::text)), '0'),
        number_year = t.yr,
        number_seq  = h.seq + t.rn,
        numbered_at = p_numbered_at
    from todo t
             join high h on h.yr = t.yr
             cross join public.legal_entity le
    where j.id = t.id
      and le.id = p_entity;
    get diagnostics n = row_count;
    return n;
end
$fn$;

comment on function ledger.trg_posting_after_insert() is
    'Statement-level invariants of ledger.posting: MZ008 immutable journals, MZ002 balance (functional and per currency), MZ001 closed periods, account rules, functional currency (docs/spec/ledger.md 7.1).';
comment on function ledger.trg_journal_after_insert() is
    'Statement-level invariants of ledger.journal: MZ006 reversal of a reversal, MZ005 generations (docs/spec/ledger.md 7.2).';
comment on function ledger.trg_journal_number_guard() is
    'A journal is numbered once (MZ008, docs/spec/ledger.md 7.3).';
comment on function ledger.fn_number_journals(uuid, timestamptz) is
    'Gapless journal numbers per entity and fiscal year; called by the ledger.number-journals job under the entity lock (ADR-011).';
