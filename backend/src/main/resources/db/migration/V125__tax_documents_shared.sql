-- V125: lane fallback of r2b 2.3 (r2-integration M5). In the merged build V120 created the table: only the SENT
-- order-reference index is added; no second clone step.
create index if not exists e_invoice_document_order_ref_idx
    on tax.e_invoice_document (tenant_id, entity_id, direction, order_reference_normalized);
