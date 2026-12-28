-- Settlement (SPEC 5.5, PRODUCT module 5): provider contracts with their rate cards, and the per-line result of matching
-- and auditing each remittance statement. Design and decisions: docs/spec/settlement.md.
--
-- Every table is entity-owned: tenant policy (platform_enable_rls) plus the restrictive entity policy
-- (platform_enable_entity_rls). Other modules read this schema only through the settlement.v_* views (V51).
-- No foreign keys into other module schemas (SPEC 1.2): statement, statement line and shipment ids are plain uuids.

create schema if not exists settlement;
comment on schema settlement is 'Settlement module: provider contracts, rate cards and per-line settlement results.';

-- The application reads every relation of the schema; writes are granted per table below (least privilege). V1's
-- default privileges cover the public schema only.
grant usage on schema settlement to mizan_app;
alter default privileges in schema settlement grant select on tables to mizan_app;
alter default privileges in schema settlement grant usage, select on sequences to mizan_app;

-- 1. Contract terms validation ---------------------------------------------------------------------------------------
-- The terms object of SPEC 5.5a without "rateCard" (its rows live in settlement.rate_card_line). The views cast its
-- scalar members, so a malformed object would break every reader: the CHECK below accepts only well-formed terms.
-- Amounts and day counts are non-negative JSON integers; basis points are 0..10000.
create or replace function settlement.json_uint(v jsonb) returns boolean
    language sql
    immutable
    parallel safe
    set search_path = pg_catalog, pg_temp
as
$fn$
select v is not null and jsonb_typeof(v) = 'number' and v::text ~ '^[0-9]+$'
$fn$;

create or replace function settlement.json_bp(v jsonb) returns boolean
    language sql
    immutable
    parallel safe
    set search_path = pg_catalog, pg_temp
as
$fn$
select case when settlement.json_uint(v) then v::text::numeric <= 10000 else false end
$fn$;

-- Sequential tests on purpose: SQL does not promise to evaluate AND operands in order, and the casts and jsonb_each()
-- below must only see members already known to be well-formed.
create or replace function settlement.contract_terms_valid(terms jsonb, currency text) returns boolean
    language plpgsql
    immutable
    parallel safe
    set search_path = pg_catalog, pg_temp
as
$fn$
declare
    entry record;
begin
    -- shape and scalar members: none of these tests can raise
    if terms is null or jsonb_typeof(terms) <> 'object' or terms ? 'rateCard'
        or (terms ->> 'currency') is distinct from currency
        or jsonb_typeof(terms -> 'zones') is distinct from 'object'
        or not settlement.json_uint(terms -> 'extraKgMinor')
        or jsonb_typeof(terms -> 'codFee') is distinct from 'object'
        or not settlement.json_bp(terms -> 'codFee' -> 'rateBp')
        or not settlement.json_uint(terms -> 'codFee' -> 'minMinor')
        or not settlement.json_uint(terms -> 'codFee' -> 'maxMinor')
        or not settlement.json_uint(terms -> 'returnFeeMinor')
        or jsonb_typeof(terms -> 'refusalFee') is distinct from 'object'
        or not settlement.json_uint(terms -> 'refusalFee' -> 'merchantMinor')
        or not settlement.json_uint(terms -> 'refusalFee' -> 'customerMinor')
        or (terms ? 'aggregatorFeeMinor' and not settlement.json_uint(terms -> 'aggregatorFeeMinor'))
        or (terms ? 'carriers' and jsonb_typeof(terms -> 'carriers') <> 'array')
        or not settlement.json_bp(terms -> 'vatRateBp')
        or coalesce(terms -> 'rounding' ->> 'mode', '') not in ('HALF_UP', 'HALF_EVEN', 'DOWN', 'UP')
        or coalesce(terms -> 'rounding' ->> 'level', '') not in ('LINE', 'STATEMENT')
        or not settlement.json_uint(terms -> 'tolerance' -> 'minor')
        or not settlement.json_bp(terms -> 'tolerance' -> 'bp')
        or coalesce(terms -> 'payout' ->> 'cadence', '')
               not in ('DAILY', 'TWICE_WEEKLY', 'WEEKLY', 'BIWEEKLY', 'MONTHLY', 'VIA_AGGREGATOR')
        or not settlement.json_uint(terms -> 'payout' -> 'minimumMinor')
        or not settlement.json_uint(terms -> 'lag' -> 'expectedBd')
        or not settlement.json_uint(terms -> 'lag' -> 'graceBd')
        or not settlement.json_uint(terms -> 'responseTimeBd')
        or jsonb_typeof(terms -> 'claimWindowsBd') is distinct from 'object'
        or jsonb_typeof(terms -> 'liability') is distinct from 'object' then
        return false;
    end if;
    if (terms -> 'codFee' ->> 'minMinor')::bigint > (terms -> 'codFee' ->> 'maxMinor')::bigint
        or not (terms -> 'liability' ? 'DEFAULT') then
        return false;
    end if;
    for entry in select w.key, w.value from jsonb_each(terms -> 'claimWindowsBd') w
        loop
            if entry.key !~ '^[A-Z][A-Z0-9_]*$' or not settlement.json_uint(entry.value) then
                return false;
            end if;
        end loop;
    for entry in select r.key, r.value from jsonb_each(terms -> 'liability') r
        loop
            if entry.key !~ '^[A-Z][A-Z0-9_]*$'
                or jsonb_typeof(entry.value) <> 'object'
                or coalesce(entry.value ->> 'rule', '')
                       not in ('FULL_EXPOSURE', 'DECLARED_VALUE_CAPPED', 'FLAT_CAP_BY_WEIGHT', 'VALUE_PLUS_SHIPPING')
                or (entry.value ? 'capMinor' and not settlement.json_uint(entry.value -> 'capMinor')) then
                return false;
            end if;
        end loop;
    return true;
end
$fn$;

comment on function settlement.contract_terms_valid(jsonb, text) is
    'True when terms is a well-formed SPEC 5.5a terms object without rateCard, in the given currency.';

grant execute on function settlement.json_uint(jsonb) to mizan_app;
grant execute on function settlement.json_bp(jsonb) to mizan_app;
grant execute on function settlement.contract_terms_valid(jsonb, text) to mizan_app;

-- 2. Provider contracts ----------------------------------------------------------------------------------------------
-- Append-only and effective-dated: a change is a new version, never an edit. The version in force on date d is the
-- highest version whose effective_from <= d; a version ends the day before the next version starts (effective_to is
-- derived in settlement.v_contract_terms). Versions of one (entity, provider) are contiguous from 1, start on
-- non-decreasing dates and keep the provider kind and currency (trigger below). Concurrent writers of the same next
-- version collide on provider_contract_version_uq.
create table settlement.provider_contract (
    id                uuid        primary key,
    tenant_id         uuid        not null references tenant (id) on delete cascade,
    entity_id         uuid        not null references legal_entity (id) on delete cascade,
    provider_party_id uuid        not null references party (id),
    kind              text        not null check (kind in ('COURIER', 'AGGREGATOR')),
    version           int         not null check (version >= 1),
    effective_from    date        not null,
    currency          char(3)     not null check (currency ~ '^[A-Z]{3}$'),
    calendar_id       uuid        not null references business_calendar (id),
    terms             jsonb       not null,
    created_by        uuid        null references app_user (id),
    created_at        timestamptz not null default now(),
    constraint provider_contract_version_uq unique (tenant_id, entity_id, provider_party_id, version),
    constraint provider_contract_scope_uq unique (tenant_id, entity_id, id),
    constraint provider_contract_terms_check check (settlement.contract_terms_valid(terms, currency))
);
create index provider_contract_provider_idx on settlement.provider_contract (tenant_id, provider_party_id);
create index provider_contract_calendar_idx on settlement.provider_contract (calendar_id);

comment on table settlement.provider_contract is
    'Effective-dated provider contract versions (append-only). The version in force on d = max(version) with effective_from <= d.';
comment on column settlement.provider_contract.id is 'Contract version id.';
comment on column settlement.provider_contract.tenant_id is 'Owning tenant (RLS).';
comment on column settlement.provider_contract.entity_id is 'Legal entity that holds the contract (entity RLS).';
comment on column settlement.provider_contract.provider_party_id is 'The courier or aggregator (public.party, kind PROVIDER).';
comment on column settlement.provider_contract.kind is 'Provider kind: COURIER or AGGREGATOR in R1 (R2 adds OWN_RIDERS, PLATFORM_WALLET, MARKETPLACE, GATEWAY).';
comment on column settlement.provider_contract.version is 'Version number, 1, 2, ... per (entity, provider); also the ETag of the provider contract resource.';
comment on column settlement.provider_contract.effective_from is 'First business date the version applies to.';
comment on column settlement.provider_contract.currency is 'ISO 4217 currency of every amount in terms and in the rate card lines.';
comment on column settlement.provider_contract.calendar_id is 'Business calendar for lags, grace and claim windows (default: the entity calendar).';
comment on column settlement.provider_contract.terms is 'SPEC 5.5a terms object without rateCard (zones, COD fee, return and refusal fees, VAT, rounding, tolerance, payout, lag, claim windows, liability, response time).';
comment on column settlement.provider_contract.created_by is 'User who created the version (null for system work).';
comment on column settlement.provider_contract.created_at is 'Technical creation time.';

-- Checks each new version against its predecessor at the end of the inserting statement (an AFTER ROW trigger sees
-- every row of the statement, so a clone that copies all versions in one INSERT passes in any row order). Not
-- deferred on purpose: inside platform_clone_tenant it must run as the owner, before the definer function returns.
create or replace function settlement.provider_contract_version_chain() returns trigger
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
declare
    previous settlement.provider_contract%rowtype;
begin
    if new.version = 1 then
        return null;
    end if;
    select c.* into previous
    from settlement.provider_contract c
    where c.tenant_id = new.tenant_id
      and c.entity_id = new.entity_id
      and c.provider_party_id = new.provider_party_id
      and c.version = new.version - 1;
    if not found then
        raise exception 'provider_contract %: version % has no version % before it', new.id, new.version,
            new.version - 1 using errcode = '23514', constraint = 'provider_contract_version_chain';
    end if;
    if new.effective_from < previous.effective_from then
        raise exception 'provider_contract %: version % starts % before version % (%)', new.id, new.version,
            new.effective_from, previous.version, previous.effective_from
            using errcode = '23514', constraint = 'provider_contract_version_chain';
    end if;
    if new.kind <> previous.kind or new.currency <> previous.currency then
        raise exception 'provider_contract %: version % changes the provider kind or currency', new.id, new.version
            using errcode = '23514', constraint = 'provider_contract_version_chain';
    end if;
    return null;
end
$fn$;
revoke execute on function settlement.provider_contract_version_chain() from public;

create trigger provider_contract_version_chain
    after insert on settlement.provider_contract
    for each row execute function settlement.provider_contract_version_chain();

select platform_enable_rls('settlement.provider_contract');
select platform_enable_entity_rls('settlement.provider_contract');
grant select, insert on settlement.provider_contract to mizan_app;

-- 3. Rate card lines --------------------------------------------------------------------------------------------------
-- The rateCard rows of a contract version (SPEC 5.5a), immutable with it. A weight band is (previous max_grams of the
-- same zone, service and fee type, max_grams]; the price of a weight w is the first band with max_grams >= w, and above
-- the largest band the largest band's amount plus terms.extraKgMinor per started kilogram.
create table settlement.rate_card_line (
    id           uuid   primary key,
    tenant_id    uuid   not null references tenant (id) on delete cascade,
    entity_id    uuid   not null references legal_entity (id) on delete cascade,
    contract_id  uuid   not null,
    line_no      int    not null check (line_no >= 1),
    zone         text   not null check (zone ~ '^[A-Z][A-Z0-9_]*$'),
    max_grams    int    not null check (max_grams > 0),
    service      text   not null default 'STANDARD' check (service ~ '^[A-Z][A-Z0-9_]*$'),
    fee_type     text   not null
        check (fee_type in ('DELIVERY', 'COD_COLLECTION', 'RETURN', 'REFUSAL', 'WEIGHT_SURCHARGE', 'OTHER')),
    amount_minor bigint not null check (amount_minor >= 0),
    constraint rate_card_line_contract_fk foreign key (tenant_id, entity_id, contract_id)
        references settlement.provider_contract (tenant_id, entity_id, id) on delete cascade,
    constraint rate_card_line_line_no_uq unique (contract_id, line_no),
    constraint rate_card_line_band_uq unique (contract_id, zone, service, fee_type, max_grams)
);
create index rate_card_line_tenant_idx on settlement.rate_card_line (tenant_id, entity_id, contract_id);

comment on table settlement.rate_card_line is
    'Rate card rows of a contract version: zone x weight band x service x fee type -> amount (append-only).';
comment on column settlement.rate_card_line.id is 'Rate card line id.';
comment on column settlement.rate_card_line.tenant_id is 'Owning tenant (RLS).';
comment on column settlement.rate_card_line.entity_id is 'Legal entity of the contract (entity RLS).';
comment on column settlement.rate_card_line.contract_id is 'Contract version the row belongs to (same tenant and entity).';
comment on column settlement.rate_card_line.line_no is 'Position in the terms rateCard array, from 1.';
comment on column settlement.rate_card_line.zone is 'Zone code of terms.zones, e.g. CAIRO.';
comment on column settlement.rate_card_line.max_grams is 'Upper bound of the weight band in grams (inclusive).';
comment on column settlement.rate_card_line.service is 'Service level, STANDARD in R1.';
comment on column settlement.rate_card_line.fee_type is 'Fee type priced by the row (DELIVERY in the seed rate cards).';
comment on column settlement.rate_card_line.amount_minor is 'Fee net of VAT in minor units of the contract currency.';

select platform_enable_rls('settlement.rate_card_line');
select platform_enable_entity_rls('settlement.rate_card_line');
grant select, insert on settlement.rate_card_line to mizan_app;

-- 4. Settlement lines -------------------------------------------------------------------------------------------------
-- One row per line of a REMITTANCE or WALLET statement, written by settlement.process-statement: the match to a
-- shipment, the fee audit against the contract, the COD check and the exceptions found. The audit result is
-- immutable; only the lifecycle (status, superseded_by_statement_id) moves:
--   HELD -> POSTED (finance manager accepts a statement that does not foot), HELD -> SUPERSEDED, POSTED -> SUPERSEDED.
-- Amounts are minor units of currency; fees are net of VAT; COD is signed (negative = refund the provider paid out).
create table settlement.settlement_line (
    id                         uuid        primary key,
    tenant_id                  uuid        not null references tenant (id) on delete cascade,
    entity_id                  uuid        not null references legal_entity (id) on delete cascade,
    statement_id               uuid        not null,
    statement_line_id          uuid        not null,
    line_no                    int         not null check (line_no >= 1),
    statement_key              text        not null check (statement_key ~ '^[^:]+:.+$'),
    statement_date             date        not null,
    revision                   int         not null default 1 check (revision >= 1),
    provider_party_id          uuid        not null references party (id),
    carrier_party_id           uuid        null references party (id),
    contract_id                uuid        null,
    line_role                  text        not null check (line_role in ('PARCEL', 'ADJUSTMENT', 'OTHER')),
    match_method               text        not null
        check (match_method in ('EXACT_AWB', 'NORMALIZED_AWB', 'ORDER_NUMBER', 'OPEN_ITEM', 'NONE')),
    status                     text        not null check (status in ('HELD', 'POSTED', 'SUPERSEDED')),
    shipment_id                uuid        null,
    awb                        text        null,
    awb_normalized             text        null,
    order_number               text        null,
    statement_status           text        null,
    return_reason              text        null,
    shipment_status            text        null,
    billed_weight_grams        int         null check (billed_weight_grams >= 0),
    currency                   char(3)     not null check (currency ~ '^[A-Z]{3}$'),
    cod_collected_minor        bigint      not null default 0,
    expected_cod_minor         bigint      null,
    fees                       jsonb       not null default '{}'::jsonb check (jsonb_typeof(fees) = 'object'),
    charged_fees_minor         bigint      not null default 0,
    expected_fees_minor        bigint      null,
    charged_vat_minor          bigint      not null default 0,
    expected_vat_minor         bigint      null,
    net_minor                  bigint      not null,
    variance_minor             bigint      null,
    exception_types            text[]      not null default '{}'::text[]
        check (exception_types <@ array ['FEE_OVERCHARGE', 'UNKNOWN_SHIPMENT', 'STATUS_CONFLICT', 'SHORT_COLLECTION',
                                         'DUPLICATE_CHARGE', 'WEIGHT_BAND_DISPUTE']::text[]),
    delivered_on               date        null,
    remit_lag_bd               int         null check (remit_lag_bd >= 0),
    superseded_by_statement_id uuid        null,
    created_at                 timestamptz not null default now(),
    constraint settlement_line_statement_line_uq unique (tenant_id, statement_line_id),
    constraint settlement_line_contract_fk foreign key (tenant_id, entity_id, contract_id)
        references settlement.provider_contract (tenant_id, entity_id, id),
    constraint settlement_line_match_check
        check ((match_method in ('EXACT_AWB', 'NORMALIZED_AWB', 'ORDER_NUMBER')) = (shipment_id is not null)),
    constraint settlement_line_open_item_check check (match_method <> 'OPEN_ITEM' or awb is not null),
    constraint settlement_line_superseded_check
        check ((status = 'SUPERSEDED') = (superseded_by_statement_id is not null)),
    constraint settlement_line_lag_check check (remit_lag_bd is null or delivered_on is not null)
);
create index settlement_line_statement_idx on settlement.settlement_line (tenant_id, statement_id, line_no);
create index settlement_line_awb_idx on settlement.settlement_line (tenant_id, provider_party_id, awb_normalized)
    where awb_normalized is not null;
create index settlement_line_shipment_idx on settlement.settlement_line (tenant_id, shipment_id)
    where shipment_id is not null;
create index settlement_line_lag_idx on settlement.settlement_line (tenant_id, entity_id, provider_party_id,
                                                                     statement_date)
    where remit_lag_bd is not null and status = 'POSTED';
create index settlement_line_contract_idx on settlement.settlement_line (contract_id) where contract_id is not null;

comment on table settlement.settlement_line is
    'Per-line result of settling a REMITTANCE or WALLET statement: match, fee audit, COD check, exceptions, lifecycle.';
comment on column settlement.settlement_line.id is 'Settlement line id.';
comment on column settlement.settlement_line.tenant_id is 'Owning tenant (RLS).';
comment on column settlement.settlement_line.entity_id is 'Legal entity of the statement (entity RLS).';
comment on column settlement.settlement_line.statement_id is 'intake.v_statement.id (no cross-schema foreign key).';
comment on column settlement.settlement_line.statement_line_id is 'intake.v_statement_line.id; one settlement line per statement line.';
comment on column settlement.settlement_line.line_no is 'Line number on the statement.';
comment on column settlement.settlement_line.statement_key is 'intake.v_statement.statement_key ({providerCode}:{statementRef}), shared by all revisions of a statement.';
comment on column settlement.settlement_line.statement_date is 'Statement date (document date of the posting and lag end date).';
comment on column settlement.settlement_line.revision is 'Statement revision, 1 for the first issue.';
comment on column settlement.settlement_line.provider_party_id is 'Statement counterparty: the courier, or the aggregator for aggregator statements.';
comment on column settlement.settlement_line.carrier_party_id is 'Carrier that moved the parcel (the courier itself, or the carrier an aggregator line names); null when unknown.';
comment on column settlement.settlement_line.contract_id is 'Contract version that priced the expected fees (the carrier''s, effective on the pickup date); null when none applied.';
comment on column settlement.settlement_line.line_role is 'PARCEL (an AWB line), ADJUSTMENT (claim credit, offset of an earlier deficit) or OTHER.';
comment on column settlement.settlement_line.match_method is 'How the line found its shipment: EXACT_AWB, NORMALIZED_AWB, ORDER_NUMBER, OPEN_ITEM (go-live item only) or NONE.';
comment on column settlement.settlement_line.status is 'HELD (statement does not foot, nothing posted), POSTED (in a RemittanceVerified or StatementRevised event) or SUPERSEDED (replaced by a revision).';
comment on column settlement.settlement_line.shipment_id is 'commerce.v_shipment.id of the matched shipment (no cross-schema foreign key).';
comment on column settlement.settlement_line.awb is 'AWB as printed on the statement.';
comment on column settlement.settlement_line.awb_normalized is 'Canonical AWB (upper case, ASCII digits, no separators) used for matching and duplicate detection.';
comment on column settlement.settlement_line.order_number is 'Order number as printed (canonicalized digits), when the layout has one.';
comment on column settlement.settlement_line.statement_status is 'Canonical delivery status printed on the statement (DELIVERED, PARTIALLY_DELIVERED, RETURNED, EXCHANGE, RETURN_PICKUP, CASH_COLLECTION).';
comment on column settlement.settlement_line.return_reason is 'REFUSED or UNREACHABLE for returned parcels, else null.';
comment on column settlement.settlement_line.shipment_status is 'Status of the matched shipment in the commerce feed when the line was settled.';
comment on column settlement.settlement_line.billed_weight_grams is 'Weight the provider billed, when the layout prints one.';
comment on column settlement.settlement_line.currency is 'ISO 4217 currency of every amount on the row.';
comment on column settlement.settlement_line.cod_collected_minor is 'COD credited on the statement line (signed; negative = refund paid out by the provider).';
comment on column settlement.settlement_line.expected_cod_minor is 'Explained expected COD: the COD before out-for-delivery adjusted for partial delivery, refusal fee, exchange or return pickup; null when unmatched.';
comment on column settlement.settlement_line.fees is 'Per fee type, net of VAT: {"DELIVERY": {"charged": 4000, "expected": 4000, "chargedVat": 560, "expectedVat": 560}, ...}; expected members are null when no contract priced the line.';
comment on column settlement.settlement_line.charged_fees_minor is 'Sum of the charged fees, net of VAT.';
comment on column settlement.settlement_line.expected_fees_minor is 'Sum of the expected fees per the contract, net of VAT; null when not priced.';
comment on column settlement.settlement_line.charged_vat_minor is 'VAT charged on the fees, as printed on the line.';
comment on column settlement.settlement_line.expected_vat_minor is 'VAT expected on the expected fees (vatRateBp, contract rounding); null when not priced.';
comment on column settlement.settlement_line.net_minor is 'Net of the line as printed: COD - fees - VAT (+ adjustment amount).';
comment on column settlement.settlement_line.variance_minor is 'Expected net minus printed net (positive = the merchant received less than expected); null when there is no expectation.';
comment on column settlement.settlement_line.exception_types is 'Exception types raised for the line (FEE_OVERCHARGE, UNKNOWN_SHIPMENT, STATUS_CONFLICT, SHORT_COLLECTION, DUPLICATE_CHARGE, WEIGHT_BAND_DISPUTE).';
comment on column settlement.settlement_line.delivered_on is 'Delivery date of the matched shipment (commerce feed), when delivered.';
comment on column settlement.settlement_line.remit_lag_bd is 'Remittance lag sample: business days from delivery to the first statement that remitted the COD (provider contract calendar); null when not a sample.';
comment on column settlement.settlement_line.superseded_by_statement_id is 'Revision (intake statement id) that superseded this line; set exactly when status = SUPERSEDED.';
comment on column settlement.settlement_line.created_at is 'Technical creation time.';

-- Lifecycle guard (MZ008 = immutable, SPEC 2.5): HELD -> POSTED | SUPERSEDED, POSTED -> SUPERSEDED; nothing else.
create or replace function settlement.settlement_line_status_guard() returns trigger
    language plpgsql
    set search_path = pg_catalog, pg_temp
as
$fn$
begin
    if new.status is distinct from old.status
        and not ((old.status = 'HELD' and new.status in ('POSTED', 'SUPERSEDED'))
            or (old.status = 'POSTED' and new.status = 'SUPERSEDED')) then
        raise exception 'settlement_line %: % -> % is not allowed', old.id, old.status, new.status
            using errcode = 'MZ008',
                detail = json_build_object('rule', 'settlement_line_status', 'from', old.status, 'to',
                                           new.status)::text;
    end if;
    return new;
end
$fn$;
revoke execute on function settlement.settlement_line_status_guard() from public;

create trigger settlement_line_status_guard
    before update of status on settlement.settlement_line
    for each row execute function settlement.settlement_line_status_guard();

select platform_enable_rls('settlement.settlement_line');
select platform_enable_entity_rls('settlement.settlement_line');
-- the audit result is immutable: only the lifecycle columns are updatable, and rows are never deleted
grant select, insert on settlement.settlement_line to mizan_app;
grant update (status, superseded_by_statement_id) on settlement.settlement_line to mizan_app;

-- 5. Clone steps (ordinals 5000-5999, docs/spec/platform.md) ---------------------------------------------------------
-- Run by platform_clone_tenant() as the owner, after the platform steps (legal_entity, party, business_calendar and
-- app_user are already copied). Every id is remapped with remap_id(), including the ids of other modules' rows
-- (statements, statement lines, shipments), which their own clone steps remap the same way.
create or replace function clone_settlement_provider_contract(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    insert into settlement.provider_contract (id, tenant_id, entity_id, provider_party_id, kind, version,
                                              effective_from, currency, calendar_id, terms, created_by, created_at)
    select remap_id(c.id, target), target, remap_id(c.entity_id, target), remap_id(c.provider_party_id, target),
           c.kind, c.version, c.effective_from, c.currency, remap_id(c.calendar_id, target), c.terms,
           remap_id(c.created_by, target), c.created_at
    from settlement.provider_contract c
    where c.tenant_id = seed
    order by c.entity_id, c.provider_party_id, c.version;
end
$fn$;

create or replace function clone_settlement_rate_card_line(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    insert into settlement.rate_card_line (id, tenant_id, entity_id, contract_id, line_no, zone, max_grams, service,
                                           fee_type, amount_minor)
    select remap_id(r.id, target), target, remap_id(r.entity_id, target), remap_id(r.contract_id, target), r.line_no,
           r.zone, r.max_grams, r.service, r.fee_type, r.amount_minor
    from settlement.rate_card_line r
    where r.tenant_id = seed;
end
$fn$;

create or replace function clone_settlement_settlement_line(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    insert into settlement.settlement_line (id, tenant_id, entity_id, statement_id, statement_line_id, line_no,
                                            statement_key, statement_date, revision, provider_party_id,
                                            carrier_party_id, contract_id, line_role, match_method, status,
                                            shipment_id, awb, awb_normalized, order_number, statement_status,
                                            return_reason, shipment_status, billed_weight_grams, currency,
                                            cod_collected_minor, expected_cod_minor, fees, charged_fees_minor,
                                            expected_fees_minor, charged_vat_minor, expected_vat_minor, net_minor,
                                            variance_minor, exception_types, delivered_on, remit_lag_bd,
                                            superseded_by_statement_id, created_at)
    select remap_id(l.id, target), target, remap_id(l.entity_id, target), remap_id(l.statement_id, target),
           remap_id(l.statement_line_id, target), l.line_no, l.statement_key, l.statement_date, l.revision,
           remap_id(l.provider_party_id, target), remap_id(l.carrier_party_id, target),
           remap_id(l.contract_id, target), l.line_role, l.match_method, l.status, remap_id(l.shipment_id, target),
           l.awb, l.awb_normalized, l.order_number, l.statement_status, l.return_reason, l.shipment_status,
           l.billed_weight_grams, l.currency, l.cod_collected_minor, l.expected_cod_minor, l.fees,
           l.charged_fees_minor, l.expected_fees_minor, l.charged_vat_minor, l.expected_vat_minor, l.net_minor,
           l.variance_minor, l.exception_types, l.delivered_on, l.remit_lag_bd,
           remap_id(l.superseded_by_statement_id, target), l.created_at
    from settlement.settlement_line l
    where l.tenant_id = seed;
end
$fn$;

revoke execute on function clone_settlement_provider_contract(uuid, uuid) from public;
revoke execute on function clone_settlement_rate_card_line(uuid, uuid) from public;
revoke execute on function clone_settlement_settlement_line(uuid, uuid) from public;

insert into tenant_clone_step (ordinal, module, clone_fn) values
    (5000, 'settlement', 'clone_settlement_provider_contract'),
    (5010, 'settlement', 'clone_settlement_rate_card_line'),
    (5020, 'settlement', 'clone_settlement_settlement_line');
