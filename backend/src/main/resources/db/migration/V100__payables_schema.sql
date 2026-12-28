-- V100: payables schema (docs/spec/r2a.md 2.4). Bills, bill lines, payment runs, payments (allocations as typed jsonb).
-- Numbers {PREFIX}-{entityCode}-{yyyy}-{seq:6} are assigned by the service under an advisory lock and never change.

create schema payables;
grant usage on schema payables to mizan_app;
alter default privileges in schema payables grant select, insert, update, delete on tables to mizan_app;

create table payables.payment_run (
    id                     uuid        primary key,
    tenant_id              uuid        not null references tenant (id) on delete cascade,
    entity_id              uuid        not null references legal_entity (id),
    number                 text        not null,
    state                  text        not null check (state in ('DRAFT', 'PROPOSED', 'APPROVED', 'FILE_GENERATED',
                                                                 'RELEASED', 'CONFIRMED', 'PARTIALLY_FAILED',
                                                                 'CANCELLED')),
    money_account_id       uuid        not null,
    currency               char(3)     not null check (currency ~ '^[A-Z]{3}$'),
    proposed_on            date        not null,
    value_date             date        not null,
    horizon_business_days  int         not null check (horizon_business_days between 0 and 30),
    horizon_date           date        not null,
    floor_minor            bigint      not null,
    projected_balance_minor bigint     not null,
    total_minor            bigint      not null default 0,
    transfer_total_minor   bigint      not null default 0,
    cheque_total_minor     bigint      not null default 0,
    payment_count          int         not null default 0 check (payment_count >= 0),
    proposal               jsonb       not null default '{}'::jsonb check (jsonb_typeof(proposal) = 'object'),
    prepared_by            uuid        not null references app_user (id),
    submitted_at           timestamptz null,
    approval_request_id    uuid        null,
    approved_at            timestamptz null,
    files                  jsonb       not null default '[]'::jsonb check (jsonb_typeof(files) = 'array'),
    file_version           int         not null default 0 check (file_version >= 0),
    released_by            uuid        null references app_user (id),
    released_at            timestamptz null,
    released_on            date        null,
    released_file_sha256   text        null check (released_file_sha256 ~ '^[0-9a-f]{64}$'),
    confirmed_on           date        null,
    cancelled_by           uuid        null references app_user (id),
    cancel_reason          text        null,
    version                int         not null default 0,
    created_at             timestamptz not null default now(),
    constraint payment_run_number_key unique (tenant_id, entity_id, number),
    constraint payment_run_dates_check check (value_date >= proposed_on),
    constraint payment_run_totals_check check (total_minor = transfer_total_minor + cheque_total_minor),
    constraint payment_run_releaser_check check (released_by is null or released_by <> prepared_by)
);
create index payment_run_state_idx on payables.payment_run (tenant_id, entity_id, state);

create table payables.bill (
    id                         uuid        primary key,
    tenant_id                  uuid        not null references tenant (id) on delete cascade,
    entity_id                  uuid        not null references legal_entity (id),
    number                     text        not null,
    kind                       text        not null
        check (kind in ('INVOICE', 'CREDIT_NOTE', 'DEBIT_NOTE', 'EXPENSE_CLAIM')),
    state                      text        not null
        check (state in ('DRAFT', 'SUBMITTED', 'MANAGER_APPROVED', 'RETURNED_FOR_INFO', 'REJECTED', 'APPROVED',
                         'SCHEDULED', 'PARTIALLY_PAID', 'PAID', 'VOIDED')),
    party_id                   uuid        null references party (id),
    party_kind                 text        null check (party_kind in ('SUPPLIER', 'EMPLOYEE')),
    vendor_invoice_number      text        null,
    vendor_invoice_number_norm text        null,
    issuer_tax_id              text        null,
    issuer_name                text        null,
    bill_date                  date        not null,
    received_on                date        not null,
    due_date                   date        not null,
    currency                   char(3)     not null check (currency ~ '^[A-Z]{3}$'),
    category                   text        not null
        check (category in ('PACKAGING', 'INVENTORY', 'MARKETING', 'PRINTING', 'TRAVEL', 'MEALS', 'OFFICE', 'SOFTWARE',
                            'PROFESSIONAL_SERVICES', 'RENT', 'UTILITIES', 'OTHER')),
    description                text        not null default '',
    net_minor                  bigint      not null default 0 check (net_minor >= 0),
    vat_minor                  bigint      not null default 0 check (vat_minor >= 0),
    rc_vat_minor               bigint      not null default 0 check (rc_vat_minor >= 0),
    total_minor                bigint      not null default 0 check (total_minor >= 0),
    allocated_minor            bigint      not null default 0 check (allocated_minor >= 0),
    cleared_minor              bigint      not null default 0 check (cleared_minor >= 0),
    settled_externally_minor   bigint      not null default 0 check (settled_externally_minor >= 0),
    wht_tax_code               text        null,
    early_discount_minor       bigint      not null default 0 check (early_discount_minor >= 0),
    early_discount_until       date        null,
    source                     text        not null check (source in ('MANUAL', 'ETA', 'UBL', 'PORTAL', 'PAYROLL')),
    e_invoice_document_id      uuid        null,
    evidence_status            text        not null
        check (evidence_status in ('VALID', 'INVALID', 'CANCELLED', 'MISSING', 'NOT_REQUIRED')),
    advance_payment_id         uuid        null,
    related_bill_id            uuid        null references payables.bill (id),
    on_hold                    boolean     not null default false,
    hold_reason                text        null,
    consignment_ref            text        null,
    duplicate_suspects         jsonb       not null default '[]'::jsonb check (jsonb_typeof(duplicate_suspects) = 'array'),
    policy_flags               jsonb       not null default '[]'::jsonb check (jsonb_typeof(policy_flags) = 'array'),
    created_by                 uuid        not null references app_user (id),
    submitted_by               uuid        null references app_user (id),
    submitted_at               timestamptz null,
    approval_request_id        uuid        null,
    approved_on                date        null,
    final_approver_id          uuid        null references app_user (id),
    return_note                text        null,
    rejection_reason           text        null,
    voided_on                  date        null,
    voided_by                  uuid        null references app_user (id),
    void_reason                text        null,
    scheduled_run_id           uuid        null references payables.payment_run (id),
    paid_on                    date        null,
    version                    int         not null default 0,
    created_at                 timestamptz not null default now(),
    constraint bill_number_key unique (tenant_id, entity_id, number),
    constraint bill_totals_check check (total_minor = net_minor + vat_minor),
    constraint bill_party_check check (party_id is not null or state in ('DRAFT', 'VOIDED')),
    constraint bill_claim_party_check check (kind <> 'EXPENSE_CLAIM' or party_kind = 'EMPLOYEE'),
    constraint bill_due_check check (due_date >= bill_date)
);
create unique index bill_vendor_number_unique on payables.bill (tenant_id, entity_id, party_id, kind,
                                                                 vendor_invoice_number_norm)
    where state <> 'VOIDED' and vendor_invoice_number_norm is not null;
create index bill_state_due_idx on payables.bill (tenant_id, entity_id, state, due_date);
create index bill_party_idx on payables.bill (tenant_id, party_id, state);
create unique index bill_e_invoice_key on payables.bill (tenant_id, e_invoice_document_id)
    where e_invoice_document_id is not null;

create table payables.bill_line (
    id                   uuid          primary key,
    tenant_id            uuid          not null references tenant (id) on delete cascade,
    entity_id            uuid          not null references legal_entity (id),
    bill_id              uuid          not null references payables.bill (id),
    party_id             uuid          null,
    line_no              int           not null check (line_no >= 1),
    description          text          not null,
    item_code            text          null,
    quantity             numeric(18, 3) not null default 1 check (quantity > 0),
    unit_price_minor     bigint        null,
    net_minor            bigint        not null check (net_minor >= 0),
    tax_code             text          not null,
    vat_rate_bp          int           not null check (vat_rate_bp >= 0),
    vat_minor            bigint        not null check (vat_minor >= 0),
    rc_vat_minor         bigint        not null default 0 check (rc_vat_minor >= 0),
    vat_treatment        text          not null
        check (vat_treatment in ('RECOVERABLE', 'PENDING_EVIDENCE', 'NON_RECOVERABLE', 'REVERSE_CHARGE', 'NONE')),
    account_id           uuid          null,
    account_code         text          null,
    cost_center          text          null,
    suggested_account_id uuid          null,
    suggestion_source    text          null check (suggestion_source in ('REMEMBERED', 'VENDOR_DEFAULT',
                                                                         'CATEGORY_DEFAULT')),
    expense_category     text          null check (expense_category in ('TRAVEL', 'MEALS', 'MARKETING', 'OFFICE',
                                                                       'PACKAGING', 'OTHER')),
    receipt_document_id  uuid          null references document (id),
    sku                  text          null,
    cost_component       text          null check (cost_component in ('GOODS', 'FREIGHT', 'CUSTOMS', 'CLEARANCE',
                                                                     'OTHER')),
    created_at           timestamptz   not null default now(),
    constraint bill_line_no_key unique (bill_id, line_no),
    constraint bill_line_rc_check check (case when vat_treatment = 'REVERSE_CHARGE' then vat_minor = 0
                                              else rc_vat_minor = 0 end)
);

create table payables.payment (
    id                     uuid        primary key,
    tenant_id              uuid        not null references tenant (id) on delete cascade,
    entity_id              uuid        not null references legal_entity (id),
    number                 text        not null,
    kind                   text        not null check (kind in ('BILL', 'ADVANCE', 'PREPAYMENT', 'REFUND', 'TAX')),
    method                 text        not null check (method in ('TRANSFER', 'CHEQUE', 'CASH')),
    state                  text        not null
        check (state in ('REQUESTED', 'APPROVED', 'SCHEDULED', 'SENT', 'PRESENTED', 'CLEARED', 'FAILED', 'BOUNCED',
                         'CANCELLED')),
    party_id               uuid        null references party (id),
    refund_id              uuid        null,
    run_id                 uuid        null references payables.payment_run (id),
    money_account_id       uuid        null,
    party_bank_account_id  uuid        null,
    currency               char(3)     not null check (currency ~ '^[A-Z]{3}$'),
    gross_minor            bigint      not null check (gross_minor >= 0),
    discount_minor         bigint      not null default 0 check (discount_minor >= 0),
    wht_minor              bigint      not null default 0 check (wht_minor >= 0),
    amount_minor           bigint      not null,
    purpose                text        null,
    needed_by              date        null,
    cheque_number          text        null,
    cheque_date            date        null,
    end_to_end_id          text        null,
    requested_by           uuid        not null references app_user (id),
    approval_request_id    uuid        null,
    approved_on            date        null,
    released_on            date        null,
    sent_at                timestamptz null,
    presented_on           date        null,
    cleared_on             date        null,
    failed_on              date        null,
    failure_reason         text        null,
    match_group_id         uuid        null,
    allocations            jsonb       not null default '[]'::jsonb check (jsonb_typeof(allocations) = 'array'),
    advance_settled_minor  bigint      not null default 0 check (advance_settled_minor >= 0),
    advance_returned_minor bigint      not null default 0 check (advance_returned_minor >= 0),
    version                int         not null default 0,
    created_at             timestamptz not null default now(),
    constraint payment_number_key unique (tenant_id, entity_id, number),
    constraint payment_amount_check check (amount_minor = gross_minor - discount_minor - wht_minor and amount_minor > 0),
    constraint payment_party_check check (party_id is not null or kind = 'REFUND'),
    constraint payment_refund_check check ((kind = 'REFUND') = (refund_id is not null)),
    constraint payment_purpose_check check (kind not in ('ADVANCE', 'PREPAYMENT')
        or (purpose is not null and needed_by is not null)),
    constraint payment_cheque_check check (method <> 'CHEQUE' or state in ('REQUESTED', 'APPROVED', 'SCHEDULED',
                                                                          'CANCELLED')
        or (cheque_number is not null and cheque_date is not null)),
    constraint payment_advance_check check (kind not in ('ADVANCE', 'PREPAYMENT')
        or advance_settled_minor + advance_returned_minor <= amount_minor),
    constraint payment_cheque_number_key unique (tenant_id, money_account_id, cheque_number)
);
create unique index payment_one_open_advance on payables.payment (tenant_id, entity_id, party_id, lower(purpose))
    where kind = 'ADVANCE' and state not in ('CANCELLED', 'FAILED', 'BOUNCED')
        and advance_settled_minor + advance_returned_minor < amount_minor;
create index payment_state_idx on payables.payment (tenant_id, entity_id, state);
create index payment_run_idx on payables.payment (run_id) where run_id is not null;
create index payment_party_idx on payables.payment (tenant_id, party_id, state);
create index payment_allocations_gin on payables.payment using gin (allocations jsonb_path_ops);

alter table payables.bill add constraint bill_advance_payment_fk foreign key (advance_payment_id)
    references payables.payment (id);

comment on table payables.bill is 'R2a: supplier invoices, credit and debit notes, expense claims.';
comment on table payables.bill_line is 'R2a: coded lines of a bill.';
comment on table payables.payment_run is 'R2a: weekly payment runs (proposal, approval, file, release).';
comment on table payables.payment is 'R2a: every outgoing payment; allocations name the open items it settles.';

select platform_enable_rls('payables.payment_run');
select platform_enable_entity_rls('payables.payment_run');
select platform_enable_rls('payables.bill');
select platform_enable_entity_rls('payables.bill');
select platform_enable_portal_fence('payables.bill', 'party_id', null, true);
select platform_enable_rls('payables.bill_line');
select platform_enable_entity_rls('payables.bill_line');
select platform_enable_portal_fence('payables.bill_line', 'party_id', null, true);
select platform_enable_rls('payables.payment');
select platform_enable_entity_rls('payables.payment');
select platform_enable_portal_fence('payables.payment', 'party_id', null, true);
