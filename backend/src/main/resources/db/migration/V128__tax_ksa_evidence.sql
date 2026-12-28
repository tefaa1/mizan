-- V128: KSA e-invoice evidence (docs/spec/r2c.md 2.4, 3.1). The R2c columns exist since V120 (r2-integration 4.1);
-- the lane fallback (create table if not exists) is a no-op in the merged build and is left out.

create unique index e_invoice_document_sha_key on tax.e_invoice_document (tenant_id, entity_id, sha256_hex)
    where source_format = 'UBL_2_1';
create unique index e_invoice_document_ksa_number_key on tax.e_invoice_document (tenant_id, entity_id,
                                                                                counterparty_party_id, internal_id,
                                                                                document_type)
    where source_format = 'UBL_2_1';
create index e_invoice_document_consignment_idx on tax.e_invoice_document (tenant_id, entity_id, consignment_ref)
    where consignment_ref is not null;

create function tax.fn_e_invoice_evidence_immutable() returns trigger
    language plpgsql
    security invoker
    set search_path = tax, public, pg_temp
as
$fn$
begin
    raise exception 'evidence of e-invoice document % is immutable', old.id
        using errcode = 'MZ008', detail = json_build_object('table', 'tax.e_invoice_document', 'id', old.id)::text;
end
$fn$;
create trigger e_invoice_evidence_immutable
    before update of source_format, type_code, invoice_subtype, consignment_ref, qr_text, qr_fields, checks,
        evidence_status, sha256_hex
    on tax.e_invoice_document
    for each row
    when ((new.source_format, new.type_code, new.invoice_subtype, new.consignment_ref, new.qr_text, new.qr_fields,
           new.checks, new.evidence_status, new.sha256_hex)
        is distinct from (old.source_format, old.type_code, old.invoice_subtype, old.consignment_ref, old.qr_text,
                          old.qr_fields, old.checks, old.evidence_status, old.sha256_hex))
execute function tax.fn_e_invoice_evidence_immutable();

create view tax.v_e_invoice_evidence with (security_invoker = true) as
select d.tenant_id,
       d.entity_id,
       d.id,
       d.source_format,
       d.external_uuid,
       d.internal_id,
       d.document_type,
       d.issuer_tax_id,
       d.issuer_name,
       d.receiver_tax_id,
       d.issued_on,
       d.currency,
       d.net_minor,
       d.vat_minor,
       d.total_minor,
       d.counterparty_party_id,
       d.raw_document_id,
       d.bill_id,
       d.type_code,
       d.invoice_subtype,
       d.consignment_ref,
       d.qr_fields,
       d.checks,
       d.evidence_status,
       d.sha256_hex,
       d.created_by,
       d.created_at
from tax.e_invoice_document d
where d.source_format in ('UBL_2_1', 'QR_TLV');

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
