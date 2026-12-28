-- V70: disputes (lane C), contracts phase. Exceptions, claims against couriers, claim lines, recoveries and their
-- allocations (SPEC 5.7, PRODUCT 4.3; internal design in docs/spec/disputes.md). Views: V71. Sandbox clone steps: V72.
--
-- Conventions of this schema:
--   * Amounts are bigint minor units of the row's currency (SPEC 2.1), never floating point.
--   * Columns named *_on and *_date hold the tenant's business date (AppClock.today(), the :today bind parameter);
--     created_at / updated_at are wall-clock technical timestamps.
--   * Foreign keys point only to disputes tables and to the public platform tables tenant, legal_entity, party, app_user
--     and document (SPEC 1.2). Ids of other modules' rows (shipments, statements, statement lines, contracts, calendars,
--     approval requests) are stored without a foreign key and remapped by the clone steps like every other id.
--   * Every table is tenant- and entity-owned: FORCE RLS with tenant_isolation plus the restrictive entity_scope policy.
--   * The application role never deletes (a tenant is deleted by platform_delete_tenant, as the owner, by cascade) and
--     updates only the columns granted below; recovery_allocation is append-only.

create schema disputes;
comment on schema disputes is
    'Disputes (lane C): exceptions, claims against couriers, evidence packs, recoveries and write-offs (SPEC 5.7).';

grant usage on schema disputes to mizan_app;

-- V1's default privileges cover public only. Tables and views created here from now on are readable, insertable and
-- updatable by the app role; DELETE is never granted, and each table below narrows UPDATE further.
alter default privileges in schema disputes grant select, insert, update on tables to mizan_app;

-- 1. Exceptions --------------------------------------------------------------------------------------------------------
create table disputes.exception_item (
    id                        uuid        primary key,
    tenant_id                 uuid        not null references tenant (id) on delete cascade,
    entity_id                 uuid        not null references legal_entity (id),
    type                      text        not null,
    state                     text        not null default 'OPEN',
    evidence_key              text        not null,
    provider_party_id         uuid        not null references party (id),
    shipment_id               uuid        null,
    awb                       text        null,
    statement_id              uuid        null,
    statement_line_ids        uuid[]      not null default '{}',
    component                 text        not null,
    fee_type                  text        null,
    currency                  text        not null,
    exposure_minor            bigint      not null,
    exposure_vat_minor        bigint      not null default 0,
    claimable_minor           bigint      not null,
    recovered_minor           bigint      not null default 0,
    written_off_minor         bigint      not null default 0,
    liability_rule            jsonb       not null,
    contract_id               uuid        null,
    contract_version          int         null,
    calendar_id               uuid        not null,
    claim_window_bd           int         not null,
    trigger_date              date        not null,
    deadline_date             date        not null,
    raised_on                 date        not null,
    evidence                  jsonb       not null default '{}'::jsonb,
    dismissal_reason          text        null,
    dismissed_by              uuid        null references app_user (id),
    dismissed_on              date        null,
    expired_on                date        null,
    recovered_on              date        null,
    write_off_prior_state     text        null,
    write_off_requested_minor bigint      null,
    write_off_reason          text        null,
    write_off_requested_by    uuid        null references app_user (id),
    write_off_requested_on    date        null,
    write_off_approval_id     uuid        null,
    written_off_on            date        null,
    version                   int         not null default 0,
    created_at                timestamptz not null default now(),
    updated_at                timestamptz not null default now(),
    constraint exception_item_type_check check (type in (
        'DELIVERED_NOT_REMITTED', 'SHORT_COLLECTION', 'FEE_OVERCHARGE', 'STATUS_CONFLICT', 'DUPLICATE_CHARGE',
        'WEIGHT_BAND_DISPUTE', 'SHORT_REMITTANCE', 'STATEMENT_DOES_NOT_FOOT', 'LOST_PARCEL', 'UNKNOWN_SHIPMENT',
        'STATEMENT_GAP', 'FEE_INVOICE_MISMATCH', 'GATEWAY_FEE_MISMATCH', 'CHARGEBACK')),
    constraint exception_item_state_check check (state in (
        'OPEN', 'IN_CLAIM', 'ACCEPTED', 'REJECTED', 'PARTIAL', 'RECOVERED', 'WRITE_OFF_REQUESTED', 'WRITTEN_OFF',
        'EXPIRED', 'DISMISSED')),
    constraint exception_item_evidence_key_check
        check (length(evidence_key) between 1 and 300 and evidence_key = btrim(evidence_key)),
    constraint exception_item_evidence_key_key unique (tenant_id, entity_id, evidence_key),
    constraint exception_item_component_check
        check ((component = 'FEE' and fee_type is not null) or (component in ('COD', 'GOODS') and fee_type is null)),
    constraint exception_item_fee_type_check
        check (fee_type in ('DELIVERY', 'COD_COLLECTION', 'RETURN', 'REFUSAL', 'WEIGHT_SURCHARGE', 'OTHER')),
    constraint exception_item_currency_check check (currency ~ '^[A-Z]{3}$'),
    constraint exception_item_exposure_check
        check (exposure_minor > 0 and exposure_vat_minor >= 0 and exposure_vat_minor <= exposure_minor),
    constraint exception_item_claimable_check check (claimable_minor >= 0 and claimable_minor <= exposure_minor),
    -- The running total of the allocations never exceeds the claimable amount, and recoveries plus write-offs never
    -- exceed the exposure. The allocation trigger below raises MZ007 first (with the exception id); this constraint is
    -- the backstop SqlStateProblems also maps to 409 over_recovery.
    constraint exception_item_recovered_check
        check (recovered_minor >= 0 and written_off_minor >= 0 and recovered_minor <= claimable_minor
            and recovered_minor + written_off_minor <= exposure_minor),
    constraint exception_item_deadline_check check (claim_window_bd > 0 and deadline_date >= trigger_date),
    constraint exception_item_liability_rule_check
        check (jsonb_typeof(liability_rule) = 'object' and liability_rule ? 'rule'),
    constraint exception_item_evidence_check check (jsonb_typeof(evidence) = 'object'),
    constraint exception_item_statement_lines_check check (array_position(statement_line_ids, null) is null),
    constraint exception_item_awb_check check (awb is null or (awb <> '' and awb !~ '\s')),
    constraint exception_item_dismissed_check
        check (state <> 'DISMISSED' or (dismissal_reason is not null and dismissed_on is not null)),
    constraint exception_item_write_off_prior_state_check
        check (write_off_prior_state in ('ACCEPTED', 'REJECTED', 'PARTIAL', 'EXPIRED')),
    constraint exception_item_write_off_requested_check
        check (state <> 'WRITE_OFF_REQUESTED'
            or (write_off_requested_minor > 0 and write_off_prior_state is not null and write_off_reason is not null)),
    constraint exception_item_written_off_check
        check ((state = 'WRITTEN_OFF') = (written_off_minor > 0)
            and (state <> 'WRITTEN_OFF' or written_off_on is not null))
);
create index exception_item_deadline_idx on disputes.exception_item (tenant_id, entity_id, deadline_date, id);
create index exception_item_state_idx on disputes.exception_item (tenant_id, entity_id, state);
create index exception_item_awb_idx on disputes.exception_item (tenant_id, provider_party_id, awb)
    where awb is not null;
create index exception_item_approval_idx on disputes.exception_item (write_off_approval_id)
    where write_off_approval_id is not null;

select platform_enable_rls('disputes.exception_item');
select platform_enable_entity_rls('disputes.exception_item');

comment on table disputes.exception_item is
    'A detected discrepancy with a courier or wallet (PRODUCT 4.3): evidence, exposure, claimable amount (capped by the '
    'contract''s liability rule) and claim deadline. One row per (entity, evidence key); raising the same key again is a '
    'no-op. State machine: docs/spec/disputes.md section 6.';
comment on column disputes.exception_item.id is 'Exception id (UUIDv7).';
comment on column disputes.exception_item.tenant_id is 'Owning tenant (RLS).';
comment on column disputes.exception_item.entity_id is 'Owning legal entity (entity RLS).';
comment on column disputes.exception_item.type is
    'ExceptionType: what was detected (DELIVERED_NOT_REMITTED, FEE_OVERCHARGE, ...). Fixed at raise time.';
comment on column disputes.exception_item.state is
    'OPEN, IN_CLAIM, ACCEPTED, REJECTED, PARTIAL, RECOVERED, WRITE_OFF_REQUESTED, WRITTEN_OFF, EXPIRED or DISMISSED.';
comment on column disputes.exception_item.evidence_key is
    'Deduplication key chosen by the producer, e.g. FEE_OVERCHARGE:NILE:NE-20261104:NE7204107783:DELIVERY or '
    'DELIVERED_NOT_REMITTED:SWIFT:SW40319948. Unique per entity.';
comment on column disputes.exception_item.provider_party_id is
    'The courier, aggregator or wallet the exception is held against (party of kind PROVIDER; BANK for STATEMENT_GAP).';
comment on column disputes.exception_item.shipment_id is 'commerce shipment concerned, if any (no foreign key).';
comment on column disputes.exception_item.awb is 'Air waybill number concerned, if any (no spaces).';
comment on column disputes.exception_item.statement_id is
    'intake statement the exception was detected on, if any (no foreign key).';
comment on column disputes.exception_item.statement_line_ids is
    'intake statement lines cited as evidence (the rows of the evidence CSV), in citation order. Empty when the '
    'evidence is not a statement row (e.g. DELIVERED_NOT_REMITTED, LOST_PARCEL).';
comment on column disputes.exception_item.component is
    'What a recovery or write-off moves in the ledger: COD (cash at courier), FEE (courier fees and their VAT) or GOODS '
    '(a lost parcel''s goods). Derived from the type and the evidence at raise time.';
comment on column disputes.exception_item.fee_type is
    'Fee type of a FEE component (DELIVERY, COD_COLLECTION, RETURN, REFUSAL, WEIGHT_SURCHARGE, OTHER); null otherwise.';
comment on column disputes.exception_item.currency is 'ISO 4217 currency of every amount on the row.';
comment on column disputes.exception_item.exposure_minor is
    'Money at stake as detected (for fee exceptions net + VAT). Fixed at raise time.';
comment on column disputes.exception_item.exposure_vat_minor is
    'The VAT part of exposure_minor (fee exceptions); 0 for COD and GOODS. Splits recovery allocations into net and VAT.';
comment on column disputes.exception_item.claimable_minor is
    'What can be claimed: exposure capped by the contract''s liability rule (liability_rule). Fixed at raise time.';
comment on column disputes.exception_item.recovered_minor is
    'Running total of recovery_allocation.amount_minor for this exception. Maintained only by the allocation trigger; '
    'never above claimable_minor (MZ007).';
comment on column disputes.exception_item.written_off_minor is
    'Amount written off by an approved WRITE_OFF (exposure minus recovered at request time); 0 unless WRITTEN_OFF.';
comment on column disputes.exception_item.liability_rule is
    'The liability rule applied when the claimable amount was computed, e.g. {"rule": "DECLARED_VALUE_CAPPED", '
    '"capMinor": 200000} or {"rule": "FULL_EXPOSURE"} (a snapshot of the contract''s rule for the type).';
comment on column disputes.exception_item.contract_id is
    'settlement contract whose terms gave the claimable amount and the deadline; null when no contract applied and '
    'the defaults were used (no foreign key).';
comment on column disputes.exception_item.contract_version is 'Version of that contract; null with contract_id.';
comment on column disputes.exception_item.calendar_id is
    'Business calendar the deadline and the expiring queue count on: the contract''s calendar, else the entity''s.';
comment on column disputes.exception_item.claim_window_bd is
    'Claim window in business days for the type (contract claim_windows, default 20).';
comment on column disputes.exception_item.trigger_date is
    'Business date the window counts from, supplied by the producer (delivery date, statement date, ...).';
comment on column disputes.exception_item.deadline_date is
    'Last business day a claim can be filed: platform_add_business_days(calendar_id, trigger_date, claim_window_bd).';
comment on column disputes.exception_item.raised_on is 'Business date the exception was raised.';
comment on column disputes.exception_item.evidence is
    'Producer evidence (JSON object): rows cited in the evidence pack and CSV plus type-specific facts '
    '(docs/spec/disputes.md section 5.2). Copied verbatim by clones: ids inside are not remapped, never look them up.';
comment on column disputes.exception_item.dismissal_reason is 'Why an analyst dismissed the exception (DISMISSED).';
comment on column disputes.exception_item.dismissed_by is 'User who dismissed the exception.';
comment on column disputes.exception_item.dismissed_on is 'Business date of the dismissal.';
comment on column disputes.exception_item.expired_on is
    'First business day after deadline_date, set when the expiry detector moved the exception to EXPIRED. Kept when a '
    'write-off follows, so the UI can still show that the exception expired.';
comment on column disputes.exception_item.recovered_on is 'Business date the exception became RECOVERED.';
comment on column disputes.exception_item.write_off_prior_state is
    'State to return to when the pending write-off is rejected (ACCEPTED, REJECTED, PARTIAL or EXPIRED).';
comment on column disputes.exception_item.write_off_requested_minor is
    'Amount of the pending or approved write-off: exposure minus recovered minus written off at request time.';
comment on column disputes.exception_item.write_off_reason is 'Reason given with the write-off request.';
comment on column disputes.exception_item.write_off_requested_by is
    'User who requested the write-off (the tenant''s system user when the expiry detector proposed it).';
comment on column disputes.exception_item.write_off_requested_on is 'Business date of the write-off request.';
comment on column disputes.exception_item.write_off_approval_id is
    'approval_request of subject type WRITE_OFF for this exception (no foreign key; platform table not in SPEC 1.2).';
comment on column disputes.exception_item.written_off_on is 'Business date the write-off was approved.';
comment on column disputes.exception_item.version is 'Optimistic concurrency version (If-Match / ETag, SPEC 2.4).';
comment on column disputes.exception_item.created_at is 'Wall-clock time the row was inserted.';
comment on column disputes.exception_item.updated_at is 'Wall-clock time of the last update.';

-- 2. Claims ------------------------------------------------------------------------------------------------------------
create table disputes.claim (
    id                        uuid        primary key,
    tenant_id                 uuid        not null references tenant (id) on delete cascade,
    entity_id                 uuid        not null references legal_entity (id),
    number                    text        not null,
    number_year               int         not null,
    number_seq                int         not null,
    provider_party_id         uuid        not null references party (id),
    state                     text        not null default 'DRAFT',
    currency                  text        not null,
    period_start              date        not null,
    period_end                date        not null,
    created_on                date        not null,
    submitted_on              date        null,
    acknowledged_on           date        null,
    responded_on              date        null,
    escalated_on              date        null,
    settled_on                date        null,
    closed_on                 date        null,
    withdrawn_on              date        null,
    response_time_bd          int         null,
    response_due_on           date        null,
    provider_reference        text        null,
    digits                    text        not null default 'LATIN',
    recipient_email           text        null,
    evidence_pack_document_id uuid        null references document (id),
    evidence_csv_document_id  uuid        null references document (id),
    email_document_id         uuid        null references document (id),
    note                      text        null,
    withdrawal_reason         text        null,
    created_by                uuid        null references app_user (id),
    version                   int         not null default 0,
    created_at                timestamptz not null default now(),
    updated_at                timestamptz not null default now(),
    constraint claim_number_key unique (tenant_id, entity_id, number),
    constraint claim_number_seq_key unique (tenant_id, entity_id, number_year, number_seq),
    constraint claim_number_check
        check (number_seq > 0 and number_year between 2000 and 9999 and number ~ '^[A-Z][A-Z0-9-]*$'),
    constraint claim_state_check check (state in (
        'DRAFT', 'SUBMITTED', 'ACKNOWLEDGED', 'RESPONDED', 'NEGOTIATING', 'ESCALATED', 'SETTLED', 'CLOSED',
        'WITHDRAWN')),
    constraint claim_currency_check check (currency ~ '^[A-Z]{3}$'),
    constraint claim_period_check check (period_start <= period_end),
    constraint claim_digits_check check (digits in ('LATIN', 'ARABIC_INDIC')),
    constraint claim_response_time_check check (response_time_bd > 0),
    -- Once submitted, a claim carries what was sent: the frozen evidence pack, the CSV and the queued e-mail.
    constraint claim_submitted_check
        check (state in ('DRAFT', 'WITHDRAWN')
            or (submitted_on is not null and response_due_on is not null and evidence_pack_document_id is not null
                and evidence_csv_document_id is not null and email_document_id is not null)),
    constraint claim_withdrawn_check
        check (state <> 'WITHDRAWN' or (withdrawn_on is not null and withdrawal_reason is not null)),
    constraint claim_closed_check check (state <> 'CLOSED' or (settled_on is not null and closed_on is not null))
);
create index claim_state_idx on disputes.claim (tenant_id, entity_id, state);
create index claim_provider_idx on disputes.claim (tenant_id, provider_party_id, state);

select platform_enable_rls('disputes.claim');
select platform_enable_entity_rls('disputes.claim');

comment on table disputes.claim is
    'A claim against one provider grouping exceptions of one entity and currency (PRODUCT 4.3 step 2). DRAFT -> '
    'SUBMITTED -> ACKNOWLEDGED -> RESPONDED -> SETTLED -> CLOSED, RESPONDED <-> NEGOTIATING, ESCALATED, WITHDRAWN.';
comment on column disputes.claim.id is 'Claim id (UUIDv7).';
comment on column disputes.claim.tenant_id is 'Owning tenant (RLS).';
comment on column disputes.claim.entity_id is 'Owning legal entity (entity RLS); every line belongs to it.';
comment on column disputes.claim.number is 'Human number CLM-{yyyy}-{nnnn}, unique per entity (e.g. CLM-2026-0001).';
comment on column disputes.claim.number_year is 'Year of created_on; the numbering restarts every year.';
comment on column disputes.claim.number_seq is
    'Sequence within entity and year, assigned under a per-entity advisory lock (not gapless).';
comment on column disputes.claim.provider_party_id is 'The provider claimed against; every line''s exception has it.';
comment on column disputes.claim.state is
    'DRAFT, SUBMITTED, ACKNOWLEDGED, RESPONDED, NEGOTIATING, ESCALATED, SETTLED, CLOSED or WITHDRAWN.';
comment on column disputes.claim.currency is 'ISO 4217 currency of every line (one currency per claim).';
comment on column disputes.claim.period_start is 'Earliest trigger date among the lines at creation.';
comment on column disputes.claim.period_end is 'Latest trigger date among the lines at creation.';
comment on column disputes.claim.created_on is 'Business date the claim was created (DRAFT).';
comment on column disputes.claim.submitted_on is 'Business date the claim was sent to the outbox (SUBMITTED).';
comment on column disputes.claim.acknowledged_on is
    'Date the provider confirmed receipt, as recorded by the analyst (or the response date when a response arrived '
    'first).';
comment on column disputes.claim.responded_on is 'Business date of the first courier decision on any line.';
comment on column disputes.claim.escalated_on is
    'First business day after response_due_on, set when the escalation detector moved the claim to ESCALATED.';
comment on column disputes.claim.settled_on is 'Business date every accepted amount was recovered (SETTLED).';
comment on column disputes.claim.closed_on is 'Business date every line reached a closable state (CLOSED).';
comment on column disputes.claim.withdrawn_on is 'Business date the claim was withdrawn (WITHDRAWN).';
comment on column disputes.claim.response_time_bd is
    'Contract response time in business days, snapshot at submission (default 10).';
comment on column disputes.claim.response_due_on is
    'Date the provider''s response is due: submitted_on (or the acknowledgement that ended an escalation) plus '
    'response_time_bd business days on the provider calendar. Past it, SUBMITTED/ACKNOWLEDGED claims escalate.';
comment on column disputes.claim.provider_reference is 'The provider''s ticket or reference, e.g. SWC-2026-1187.';
comment on column disputes.claim.digits is
    'Digits of the evidence pack: LATIN or ARABIC_INDIC (PRODUCT 4.3 step 3), frozen at submission.';
comment on column disputes.claim.recipient_email is 'Address the claim e-mail was queued to (simulated outbox).';
comment on column disputes.claim.evidence_pack_document_id is
    'EVIDENCE_PACK document (bilingual print HTML) stored at submission; what was sent is what GET returns afterwards.';
comment on column disputes.claim.evidence_csv_document_id is
    'EVIDENCE_CSV document (cited statement rows, CSV-injection-escaped) stored at submission and attached to the '
    'e-mail.';
comment on column disputes.claim.email_document_id is 'EMAIL document the outbox queued for the submission.';
comment on column disputes.claim.note is 'Free-text note of the analyst, shown on the claim and in the e-mail.';
comment on column disputes.claim.withdrawal_reason is 'Why the claim was withdrawn (WITHDRAWN).';
comment on column disputes.claim.created_by is 'User who created the claim.';
comment on column disputes.claim.version is 'Optimistic concurrency version (If-Match / ETag, SPEC 2.4, PRODUCT 8.5).';
comment on column disputes.claim.created_at is 'Wall-clock time the row was inserted.';
comment on column disputes.claim.updated_at is 'Wall-clock time of the last update.';

-- 3. Claim lines -------------------------------------------------------------------------------------------------------
-- One row per exception in a claim: the amount claimed, the provider's decision and the finance manager's acceptance of
-- a rejection. An exception is held by at most one claim at a time (released is null); a withdrawn claim keeps its
-- lines (released = WITHDRAWN) for the record, so the exception can be claimed again.
create table disputes.claim_line (
    id                    uuid        primary key,
    tenant_id             uuid        not null references tenant (id) on delete cascade,
    entity_id             uuid        not null references legal_entity (id),
    claim_id              uuid        not null references disputes.claim (id),
    exception_id          uuid        not null references disputes.exception_item (id),
    line_no               int         not null,
    released              text        null,
    released_on           date        null,
    claimed_minor         bigint      not null,
    decision              text        null,
    accepted_minor        bigint      not null default 0,
    reason_code           text        null,
    decided_on            date        null,
    decision_source       text        null,
    response_statement_id uuid        null,
    response_line_id      uuid        null,
    rejection_accepted_by uuid        null references app_user (id),
    rejection_accepted_on date        null,
    rejection_note        text        null,
    created_at            timestamptz not null default now(),
    updated_at            timestamptz not null default now(),
    constraint claim_line_claim_exception_key unique (claim_id, exception_id),
    constraint claim_line_line_no_key unique (claim_id, line_no),
    constraint claim_line_line_no_check check (line_no > 0),
    constraint claim_line_released_check
        check ((released is null) = (released_on is null) and released in ('REMOVED', 'WITHDRAWN')),
    constraint claim_line_claimed_check check (claimed_minor > 0),
    constraint claim_line_decision_check check (
        (decision is null and accepted_minor = 0 and decided_on is null and decision_source is null)
        or (decision is not null and decided_on is not null and decision_source is not null
            and ((decision = 'ACCEPTED' and accepted_minor = claimed_minor)
                or (decision = 'REJECTED' and accepted_minor = 0)
                or (decision = 'PARTIAL' and accepted_minor > 0 and accepted_minor < claimed_minor)))),
    constraint claim_line_decision_source_check check (decision_source in ('RESPONSE_FILE', 'MANUAL', 'LUMP_SUM')),
    constraint claim_line_rejection_check
        check ((rejection_accepted_by is null) = (rejection_accepted_on is null)
            and (rejection_accepted_on is null or decision in ('REJECTED', 'PARTIAL')))
);
-- The invariant "an exception is in at most one claim at a time".
create unique index claim_line_held_exception_idx on disputes.claim_line (exception_id) where released is null;
create index claim_line_exception_idx on disputes.claim_line (tenant_id, exception_id);

select platform_enable_rls('disputes.claim_line');
select platform_enable_entity_rls('disputes.claim_line');

comment on table disputes.claim_line is
    'An exception in a claim: amount claimed, the provider''s decision and the acceptance of a rejection. Needed besides '
    'exception_item because an exception can be claimed again after a withdrawal and each claim keeps its own record.';
comment on column disputes.claim_line.id is 'Line id (UUIDv7).';
comment on column disputes.claim_line.tenant_id is 'Owning tenant (RLS).';
comment on column disputes.claim_line.entity_id is 'Owning legal entity (entity RLS), the claim''s.';
comment on column disputes.claim_line.claim_id is 'The claim.';
comment on column disputes.claim_line.exception_id is 'The exception claimed.';
comment on column disputes.claim_line.line_no is 'Position in the claim, the evidence pack and the CSV (1, 2, ...).';
comment on column disputes.claim_line.released is
    'Null while the line holds its exception; REMOVED when it left a DRAFT claim (the exception expired before '
    'submission), WITHDRAWN when the claim was withdrawn.';
comment on column disputes.claim_line.released_on is 'Business date the line was released.';
comment on column disputes.claim_line.claimed_minor is 'Amount claimed: the exception''s claimable amount when added.';
comment on column disputes.claim_line.decision is
    'Provider decision: ACCEPTED (all of claimed_minor), PARTIAL (part of it) or REJECTED; null while awaited.';
comment on column disputes.claim_line.accepted_minor is 'Amount the provider accepted (0 while awaited or rejected).';
comment on column disputes.claim_line.reason_code is 'Provider reason code of the decision, e.g. RTS-CONFIRMED.';
comment on column disputes.claim_line.decided_on is 'Response date of the decision.';
comment on column disputes.claim_line.decision_source is
    'Where the decision came from: RESPONSE_FILE (COURIER_RESPONSE statement), MANUAL or LUMP_SUM (an approved '
    'lump-sum allocation counts as acceptance of the allocated amount).';
comment on column disputes.claim_line.response_statement_id is
    'intake COURIER_RESPONSE statement that carried the decision (no foreign key).';
comment on column disputes.claim_line.response_line_id is 'intake statement line of the decision (no foreign key).';
comment on column disputes.claim_line.rejection_accepted_by is
    'Finance manager who accepted the rejected (or refused partial) amount as not recoverable '
    '(claims:accept-rejection). Accepting books nothing; a loss goes through a write-off instead.';
comment on column disputes.claim_line.rejection_accepted_on is 'Business date of that acceptance.';
comment on column disputes.claim_line.rejection_note is 'Note given with the acceptance.';
comment on column disputes.claim_line.created_at is 'Wall-clock time the row was inserted.';
comment on column disputes.claim_line.updated_at is 'Wall-clock time of the last update.';

-- 4. Recoveries --------------------------------------------------------------------------------------------------------
create table disputes.recovery (
    id                     uuid        primary key,
    tenant_id              uuid        not null references tenant (id) on delete cascade,
    entity_id              uuid        not null references legal_entity (id),
    claim_id               uuid        not null references disputes.claim (id),
    provider_party_id      uuid        not null references party (id),
    kind                   text        not null,
    state                  text        not null,
    document_number        text        not null,
    document_date          date        not null,
    currency               text        not null,
    net_minor              bigint      not null,
    vat_minor              bigint      not null default 0,
    amount_minor           bigint      not null,
    allocated_minor        bigint      not null default 0,
    receivable_key         text        not null,
    statement_id           uuid        null,
    statement_line_id      uuid        null,
    attachment_document_id uuid        null references document (id),
    proposed_allocations   jsonb       null,
    approval_request_id    uuid        null,
    recorded_on            date        not null,
    recorded_by            uuid        null references app_user (id),
    note                   text        null,
    version                int         not null default 0,
    created_at             timestamptz not null default now(),
    updated_at             timestamptz not null default now(),
    constraint recovery_claim_key unique (id, claim_id),
    constraint recovery_kind_check
        check (kind in ('CREDIT_NOTE', 'STATEMENT_ADJUSTMENT', 'BANK_TRANSFER', 'LUMP_SUM')),
    constraint recovery_state_check check (state in ('PENDING_APPROVAL', 'ALLOCATED', 'REJECTED')),
    constraint recovery_document_number_check check (document_number ~ '^[A-Za-z0-9][A-Za-z0-9._/-]{0,63}$'),
    constraint recovery_currency_check check (currency ~ '^[A-Z]{3}$'),
    constraint recovery_amount_check
        check (net_minor >= 0 and vat_minor >= 0 and amount_minor > 0 and amount_minor = net_minor + vat_minor),
    constraint recovery_allocated_check check (allocated_minor >= 0 and allocated_minor <= amount_minor),
    constraint recovery_receivable_key_check check (receivable_key ~ '^[A-Z][A-Z0-9_]*:\S+$'),
    constraint recovery_lump_sum_check
        check ((kind = 'LUMP_SUM') = (proposed_allocations is not null)
            and (proposed_allocations is null or jsonb_typeof(proposed_allocations) = 'array')),
    constraint recovery_pending_check check (state <> 'PENDING_APPROVAL' or kind = 'LUMP_SUM')
);
-- The same provider document is recorded once (a rejected lump sum frees its reference).
create unique index recovery_document_idx
    on disputes.recovery (tenant_id, entity_id, provider_party_id, kind, document_number)
    where state <> 'REJECTED';
create index recovery_claim_idx on disputes.recovery (claim_id);
create index recovery_recorded_idx on disputes.recovery (tenant_id, entity_id, recorded_on);

select platform_enable_rls('disputes.recovery');
select platform_enable_entity_rls('disputes.recovery');

comment on table disputes.recovery is
    'Money recovered on a claim (PRODUCT 4.3 step 6): a courier credit note, an ADJUSTMENT line of a later statement, a '
    'bank transfer or a lump-sum compensation (allocated by largest remainder after approval).';
comment on column disputes.recovery.id is 'Recovery id (UUIDv7); the ClaimRecovered event key is ClaimRecovered:{id}.';
comment on column disputes.recovery.tenant_id is 'Owning tenant (RLS).';
comment on column disputes.recovery.entity_id is 'Owning legal entity (entity RLS), the claim''s.';
comment on column disputes.recovery.claim_id is 'The claim recovered on.';
comment on column disputes.recovery.provider_party_id is 'The provider who pays (the claim''s).';
comment on column disputes.recovery.kind is 'CREDIT_NOTE, STATEMENT_ADJUSTMENT, BANK_TRANSFER or LUMP_SUM.';
comment on column disputes.recovery.state is
    'PENDING_APPROVAL (lump sum awaiting LUMP_SUM_ALLOCATION approval), ALLOCATED (allocations made, the '
    'ClaimRecovered event submitted) or REJECTED (lump sum refused; nothing allocated).';
comment on column disputes.recovery.document_number is
    'Provider document number: credit note number, statement reference, bank reference or settlement reference '
    '(no spaces; it becomes part of an open-item key).';
comment on column disputes.recovery.document_date is 'Date of the provider document; the business event''s date.';
comment on column disputes.recovery.currency is 'ISO 4217 currency, the claim''s.';
comment on column disputes.recovery.net_minor is 'Net amount of the document (credit notes carry net and VAT).';
comment on column disputes.recovery.vat_minor is 'VAT amount of the document; 0 for COD-only recoveries.';
comment on column disputes.recovery.amount_minor is 'Gross amount: net_minor + vat_minor.';
comment on column disputes.recovery.allocated_minor is
    'Running total of its allocations, maintained only by the allocation trigger; amount_minor - allocated_minor is '
    'unallocated (MZ009 when exceeded).';
comment on column disputes.recovery.receivable_key is
    'Open-item key the ClaimRecovered posting debits on REMITTANCE_IN_TRANSIT: REMIT:{providerCode}:CN-{number} for '
    'credit notes, REMIT:{providerCode}:CLM-{claimNumber} otherwise unless given (docs/spec/disputes.md 9.7).';
comment on column disputes.recovery.statement_id is 'intake statement of a STATEMENT_ADJUSTMENT (no foreign key).';
comment on column disputes.recovery.statement_line_id is
    'intake ADJUSTMENT statement line of a STATEMENT_ADJUSTMENT (no foreign key).';
comment on column disputes.recovery.attachment_document_id is 'The provider document (e.g. credit note PDF), if uploaded.';
comment on column disputes.recovery.proposed_allocations is
    'LUMP_SUM only: the largest-remainder proposal [{"exceptionId", "amountMinor", "vatMinor"}] the approval applies.';
comment on column disputes.recovery.approval_request_id is
    'LUMP_SUM only: the LUMP_SUM_ALLOCATION approval_request (no foreign key).';
comment on column disputes.recovery.recorded_on is 'Business date the recovery was recorded.';
comment on column disputes.recovery.recorded_by is 'User who recorded it.';
comment on column disputes.recovery.note is 'Free-text note.';
comment on column disputes.recovery.version is 'Optimistic concurrency version.';
comment on column disputes.recovery.created_at is 'Wall-clock time the row was inserted.';
comment on column disputes.recovery.updated_at is 'Wall-clock time of the last update.';

-- 5. Recovery allocations (append-only) --------------------------------------------------------------------------------
create table disputes.recovery_allocation (
    id           uuid        primary key,
    tenant_id    uuid        not null references tenant (id) on delete cascade,
    entity_id    uuid        not null references legal_entity (id),
    recovery_id  uuid        not null,
    claim_id     uuid        not null,
    exception_id uuid        not null references disputes.exception_item (id),
    amount_minor bigint      not null,
    vat_minor    bigint      not null default 0,
    allocated_on date        not null,
    allocated_by uuid        null references app_user (id),
    created_at   timestamptz not null default now(),
    -- the recovery's claim and the line's claim are the same claim
    constraint recovery_allocation_recovery_fkey foreign key (recovery_id, claim_id)
        references disputes.recovery (id, claim_id),
    constraint recovery_allocation_line_fkey foreign key (claim_id, exception_id)
        references disputes.claim_line (claim_id, exception_id),
    constraint recovery_allocation_exception_key unique (recovery_id, exception_id),
    constraint recovery_allocation_amount_check check (amount_minor > 0 and vat_minor >= 0 and vat_minor <= amount_minor)
);
create index recovery_allocation_exception_idx on disputes.recovery_allocation (exception_id);
create index recovery_allocation_claim_idx on disputes.recovery_allocation (claim_id);

select platform_enable_rls('disputes.recovery_allocation');
select platform_enable_entity_rls('disputes.recovery_allocation');

comment on table disputes.recovery_allocation is
    'Part of a recovery applied to one exception of the claim. Append-only: the app role can insert and read only. '
    'Every insert moves the running totals exception_item.recovered_minor and recovery.allocated_minor (trigger '
    'recovery_allocation_apply), which never exceed the claimable amount (MZ007) or the recovery amount (MZ009).';
comment on column disputes.recovery_allocation.id is 'Allocation id (UUIDv7).';
comment on column disputes.recovery_allocation.tenant_id is 'Owning tenant (RLS).';
comment on column disputes.recovery_allocation.entity_id is 'Owning legal entity (entity RLS), the claim''s.';
comment on column disputes.recovery_allocation.recovery_id is 'The recovery allocated.';
comment on column disputes.recovery_allocation.claim_id is
    'The claim of both the recovery and the line (composite foreign keys keep them equal).';
comment on column disputes.recovery_allocation.exception_id is 'The exception (claim line) recovered.';
comment on column disputes.recovery_allocation.amount_minor is 'Amount applied to the exception, VAT included.';
comment on column disputes.recovery_allocation.vat_minor is
    'VAT part of amount_minor for FEE exceptions (pro rata of the exception''s exposure VAT); 0 for COD and GOODS.';
comment on column disputes.recovery_allocation.allocated_on is 'Business date of the allocation.';
comment on column disputes.recovery_allocation.allocated_by is
    'User who recorded the recovery or approved the lump sum; null for system allocations.';
comment on column disputes.recovery_allocation.created_at is 'Wall-clock time the row was inserted.';

-- 6. Running totals and the MZ007 guard --------------------------------------------------------------------------------
-- AFTER INSERT, so the row has already passed the RLS WITH CHECK of recovery_allocation (tenant and entity scope) and
-- the composite foreign keys are about to be checked. SECURITY DEFINER: the running totals are not updatable by the app
-- role (column grants below), so only an allocation can move them. The function therefore filters by the new row's
-- tenant and entity itself. Row locks on the exception and the recovery serialize concurrent allocations; callers
-- insert several allocations in exception id order to avoid deadlocks.
create or replace function disputes.recovery_allocation_apply() returns trigger
    language plpgsql
    security definer
    set search_path = pg_catalog, public, pg_temp
as
$fn$
declare
    item   record;
    target record;
begin
    select e.claimable_minor, e.exposure_minor, e.recovered_minor, e.written_off_minor, e.currency
    into item
    from disputes.exception_item e
    where e.id = new.exception_id and e.tenant_id = new.tenant_id and e.entity_id = new.entity_id
    for update;
    if not found then
        raise exception 'recovery allocation %: exception % does not belong to the allocation''s entity',
            new.id, new.exception_id using errcode = '23503';
    end if;

    select r.amount_minor, r.allocated_minor, r.currency
    into target
    from disputes.recovery r
    where r.id = new.recovery_id and r.tenant_id = new.tenant_id and r.entity_id = new.entity_id
    for update;
    if not found then
        raise exception 'recovery allocation %: recovery % does not belong to the allocation''s entity',
            new.id, new.recovery_id using errcode = '23503';
    end if;
    if target.currency <> item.currency then
        raise exception 'recovery allocation %: recovery currency % differs from exception currency %',
            new.id, target.currency, item.currency using errcode = '23514';
    end if;

    if new.amount_minor > item.claimable_minor - item.recovered_minor
        or new.amount_minor > item.exposure_minor - item.written_off_minor - item.recovered_minor then
        raise exception 'recovery allocation of % to exception % exceeds its claimable amount % (already recovered %)',
            new.amount_minor, new.exception_id, item.claimable_minor, item.recovered_minor
            using errcode = 'MZ007',
                detail = json_build_object('exceptionId', new.exception_id, 'claimableMinor', item.claimable_minor,
                                           'recoveredMinor', item.recovered_minor,
                                           'amountMinor', new.amount_minor)::text;
    end if;
    if new.amount_minor > target.amount_minor - target.allocated_minor then
        raise exception 'recovery allocation of % exceeds the unallocated % of recovery %',
            new.amount_minor, target.amount_minor - target.allocated_minor, new.recovery_id
            using errcode = 'MZ009',
                detail = json_build_object('recoveryId', new.recovery_id, 'amountMinor', new.amount_minor,
                                           'unallocatedMinor', target.amount_minor - target.allocated_minor)::text;
    end if;

    update disputes.exception_item e
    set recovered_minor = e.recovered_minor + new.amount_minor
    where e.id = new.exception_id;
    update disputes.recovery r
    set allocated_minor = r.allocated_minor + new.amount_minor
    where r.id = new.recovery_id;
    return null;
end
$fn$;
revoke execute on function disputes.recovery_allocation_apply() from public;

create trigger recovery_allocation_apply
    after insert on disputes.recovery_allocation
    for each row execute function disputes.recovery_allocation_apply();

-- 7. Grants ------------------------------------------------------------------------------------------------------------
-- The default privileges above gave SELECT, INSERT, UPDATE on every table. UPDATE is narrowed to the columns the
-- workflows change: identities, evidence, amounts claimed and the running totals stay fixed for the app role.
revoke update on disputes.exception_item from mizan_app;
grant update (state, version, updated_at, dismissal_reason, dismissed_by, dismissed_on, expired_on, recovered_on,
              write_off_prior_state, write_off_requested_minor, write_off_reason, write_off_requested_by,
              write_off_requested_on, write_off_approval_id, written_off_minor, written_off_on)
    on disputes.exception_item to mizan_app;

revoke update on disputes.claim from mizan_app;
grant update (state, version, updated_at, submitted_on, acknowledged_on, responded_on, escalated_on, settled_on,
              closed_on, withdrawn_on, response_time_bd, response_due_on, provider_reference, digits, recipient_email,
              evidence_pack_document_id, evidence_csv_document_id, email_document_id, note, withdrawal_reason)
    on disputes.claim to mizan_app;

revoke update on disputes.claim_line from mizan_app;
grant update (released, released_on, decision, accepted_minor, reason_code, decided_on, decision_source,
              response_statement_id, response_line_id, rejection_accepted_by, rejection_accepted_on, rejection_note,
              updated_at)
    on disputes.claim_line to mizan_app;

revoke update on disputes.recovery from mizan_app;
grant update (state, approval_request_id, version, updated_at) on disputes.recovery to mizan_app;

-- Append-only.
revoke update, delete on disputes.recovery_allocation from mizan_app;
