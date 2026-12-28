-- V120: received and issued e-invoice documents (docs/spec/r2a.md 2.5; r2-integration 4.1: one complete column list
-- for R2a, R2b and R2c). DENY for portal. Clone step 12000.

alter default privileges in schema tax grant select, insert, update on tables to mizan_app;

create table tax.e_invoice_document (
    id                         uuid        primary key,
    tenant_id                  uuid        not null references tenant (id) on delete cascade,
    entity_id                  uuid        not null references legal_entity (id),
    direction                  text        not null check (direction in ('RECEIVED', 'SENT')),
    country_pack               text        not null default 'EG' check (country_pack in ('EG', 'KSA')),
    source                     text        not null check (source in ('ETA_SYNC', 'RECEIPT_CSV', 'UPLOAD')),
    external_uuid              text        null,
    submission_uuid            text        null,
    long_id                    text        null,
    internal_id                text        null,
    document_type              text        not null
        check (document_type in ('INVOICE', 'CREDIT_NOTE', 'DEBIT_NOTE', 'RECEIPT', 'RETURN_RECEIPT')),
    type_version               text        null,
    status                     text        null,
    issuer_tax_id              text        not null,
    issuer_name                text        not null,
    receiver_tax_id            text        null,
    receiver_name              text        null,
    counterparty_party_id      uuid        null references party (id),
    issued_on                  date        not null,
    received_at                timestamptz null,
    currency                   char(3)     not null check (currency ~ '^[A-Z]{3}$'),
    net_minor                  bigint      not null,
    vat_minor                  bigint      not null,
    total_minor                bigint      not null,
    lines                      jsonb       not null default '[]'::jsonb check (jsonb_typeof(lines) = 'array'),
    payload                    jsonb       not null default '{}'::jsonb check (jsonb_typeof(payload) = 'object'),
    referenced_uuids           jsonb       not null default '[]'::jsonb check (jsonb_typeof(referenced_uuids) = 'array'),
    order_reference            text        null,
    order_reference_normalized text        null,
    import_statement_id        uuid        null,
    raw_document_id            uuid        null references document (id),
    bill_id                    uuid        null,
    status_checked_at          timestamptz null,
    created_by                 uuid        null references app_user (id),
    version                    int         not null default 0,
    created_at                 timestamptz not null default now(),
    source_format              text        not null default 'ETA_JSON',
    type_code                  text        null,
    invoice_subtype            text        null,
    consignment_ref            text        null,
    qr_text                    text        null,
    qr_fields                  jsonb       null,
    checks                     jsonb       not null default '[]'::jsonb check (jsonb_typeof(checks) = 'array'),
    evidence_status            text        null,
    sha256_hex                 text        null,
    constraint e_invoice_document_totals_check check (net_minor + vat_minor = total_minor),
    constraint e_invoice_document_status_check
        check (status in ('VALID', 'INVALID', 'CANCELLED', 'REJECTED') or (status is null and source <> 'ETA_SYNC')),
    constraint e_invoice_document_uuid_key unique (tenant_id, entity_id, direction, external_uuid),
    constraint e_invoice_document_source_format_check
        check (source_format in ('ETA_JSON', 'UBL_2_1', 'QR_TLV', 'RECEIPT_CSV')),
    constraint e_invoice_document_consignment_ref_check
        check (consignment_ref is null or consignment_ref ~ '^CN-[A-Z]{2}-\d{4}-\d{3}$'),
    constraint e_invoice_document_qr_text_check check (qr_text is null or length(qr_text) <= 1000),
    constraint e_invoice_document_evidence_status_check
        check (evidence_status in ('VALID', 'VALID_WITH_WARNINGS', 'MISMATCH', 'INVALID')),
    constraint e_invoice_document_external_uuid_check check (external_uuid is not null or country_pack = 'KSA')
);
create index e_invoice_document_issued_idx on tax.e_invoice_document (tenant_id, entity_id, issued_on);
create index e_invoice_document_issuer_idx on tax.e_invoice_document (tenant_id, entity_id, counterparty_party_id,
                                                                     internal_id);
comment on table tax.e_invoice_document is
    'R2a/R2b/R2c: e-invoices and e-receipts received from suppliers (ETA, UBL, QR) and issued by the merchant.';
select platform_enable_rls('tax.e_invoice_document');
select platform_enable_entity_rls('tax.e_invoice_document');

-- Base columns are write-once except status, status_checked_at, counterparty_party_id (null -> value), bill_id, version.
create function tax.fn_e_invoice_document_immutable() returns trigger
    language plpgsql
    security invoker
    set search_path = tax, public, pg_temp
as
$fn$
begin
    if tg_op = 'DELETE' and pg_trigger_depth() > 1 then
        return old; -- the cascade of a deleted sandbox tenant
    end if;
    if tg_op = 'DELETE'
        or (new.id, new.tenant_id, new.entity_id, new.direction, new.country_pack, new.source, new.external_uuid,
            new.submission_uuid, new.long_id, new.internal_id, new.document_type, new.type_version, new.issuer_tax_id,
            new.issuer_name, new.receiver_tax_id, new.receiver_name, new.issued_on, new.received_at, new.currency,
            new.net_minor, new.vat_minor, new.total_minor, new.lines, new.payload, new.referenced_uuids,
            new.order_reference, new.order_reference_normalized, new.import_statement_id, new.raw_document_id,
            new.created_by, new.created_at)
        is distinct from
           (old.id, old.tenant_id, old.entity_id, old.direction, old.country_pack, old.source, old.external_uuid,
            old.submission_uuid, old.long_id, old.internal_id, old.document_type, old.type_version, old.issuer_tax_id,
            old.issuer_name, old.receiver_tax_id, old.receiver_name, old.issued_on, old.received_at, old.currency,
            old.net_minor, old.vat_minor, old.total_minor, old.lines, old.payload, old.referenced_uuids,
            old.order_reference, old.order_reference_normalized, old.import_statement_id, old.raw_document_id,
            old.created_by, old.created_at)
        or (old.counterparty_party_id is not null and new.counterparty_party_id is distinct from
                                                       old.counterparty_party_id) then
        raise exception 'e-invoice document % is immutable', old.id
            using errcode = 'MZ008',
                detail = json_build_object('table', 'tax.e_invoice_document', 'id', old.id)::text;
    end if;
    return new;
end
$fn$;
create trigger e_invoice_document_immutable
    before update or delete on tax.e_invoice_document
    for each row
execute function tax.fn_e_invoice_document_immutable();

create view tax.v_e_invoice_document with (security_invoker = true) as
select d.tenant_id,
       d.entity_id,
       d.id,
       d.direction,
       d.country_pack,
       d.source,
       d.external_uuid,
       d.submission_uuid,
       d.long_id,
       d.internal_id,
       d.document_type,
       d.type_version,
       d.status,
       d.issuer_tax_id,
       d.issuer_name,
       d.receiver_tax_id,
       d.receiver_name,
       d.counterparty_party_id,
       d.issued_on,
       d.received_at,
       d.currency,
       d.net_minor,
       d.vat_minor,
       d.total_minor,
       d.lines,
       d.referenced_uuids,
       d.order_reference,
       d.order_reference_normalized,
       d.import_statement_id,
       d.raw_document_id,
       d.bill_id,
       d.status_checked_at,
       d.created_by,
       d.version,
       d.created_at,
       d.source_format,
       d.type_code,
       d.invoice_subtype,
       d.consignment_ref,
       d.qr_text,
       d.qr_fields,
       d.checks,
       d.evidence_status,
       d.sha256_hex
from tax.e_invoice_document d;

create function public.clone_tax_e_invoice_document(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    insert into tax.e_invoice_document (id, tenant_id, entity_id, direction, country_pack, source, external_uuid,
                                        submission_uuid, long_id, internal_id, document_type, type_version, status,
                                        issuer_tax_id, issuer_name, receiver_tax_id, receiver_name,
                                        counterparty_party_id, issued_on, received_at, currency, net_minor, vat_minor,
                                        total_minor, lines, payload, referenced_uuids, order_reference,
                                        order_reference_normalized, import_statement_id, raw_document_id, bill_id,
                                        status_checked_at, created_by, version, created_at, source_format, type_code,
                                        invoice_subtype, consignment_ref, qr_text, qr_fields, checks, evidence_status,
                                        sha256_hex)
    select remap_id(d.id, target), target, remap_id(d.entity_id, target), d.direction, d.country_pack, d.source,
           d.external_uuid, d.submission_uuid, d.long_id, d.internal_id, d.document_type, d.type_version, d.status,
           d.issuer_tax_id, d.issuer_name, d.receiver_tax_id, d.receiver_name,
           remap_id(d.counterparty_party_id, target), d.issued_on, d.received_at, d.currency, d.net_minor,
           d.vat_minor, d.total_minor, d.lines, d.payload, d.referenced_uuids, d.order_reference,
           d.order_reference_normalized, remap_id(d.import_statement_id, target), remap_id(d.raw_document_id, target),
           remap_id(d.bill_id, target), d.status_checked_at, remap_id(d.created_by, target), d.version, d.created_at,
           d.source_format, d.type_code, d.invoice_subtype, d.consignment_ref, d.qr_text, d.qr_fields, d.checks,
           d.evidence_status, d.sha256_hex
    from tax.e_invoice_document d
    where d.tenant_id = seed;
end
$fn$;
revoke execute on function public.clone_tax_e_invoice_document(uuid, uuid) from public;
insert into tenant_clone_step (ordinal, module, clone_fn) values (12000, 'tax', 'clone_tax_e_invoice_document');

-- Views are read-only for the application (schema default privileges would grant writes on new views).
do $views$
declare
    v text;
begin
    for v in select format('%I.%I', schemaname, viewname) from pg_views where schemaname = 'tax'
        loop
            execute format('revoke insert, update, delete, truncate on %s from mizan_app', v);
        end loop;
end
$views$;
