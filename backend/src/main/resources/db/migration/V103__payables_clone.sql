-- V103: payables clone steps 10000-10030 (r2-integration 2.3). Bills first without their back-links to runs and
-- advances; the payment step restores them after the payments exist.

create function public.clone_payables_bill(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    insert into payables.bill (id, tenant_id, entity_id, number, kind, state, party_id, party_kind,
                               vendor_invoice_number, vendor_invoice_number_norm, issuer_tax_id, issuer_name, bill_date,
                               received_on, due_date, currency, category, description, net_minor, vat_minor,
                               rc_vat_minor, total_minor, allocated_minor, cleared_minor, settled_externally_minor,
                               wht_tax_code, early_discount_minor, early_discount_until, source, e_invoice_document_id,
                               evidence_status, advance_payment_id, related_bill_id, on_hold, hold_reason,
                               consignment_ref, duplicate_suspects, policy_flags, created_by, submitted_by,
                               submitted_at, approval_request_id, approved_on, final_approver_id, return_note,
                               rejection_reason, voided_on, voided_by, void_reason, scheduled_run_id, paid_on, version,
                               created_at)
    select remap_id(b.id, target), target, remap_id(b.entity_id, target), b.number, b.kind, b.state,
           remap_id(b.party_id, target), b.party_kind, b.vendor_invoice_number, b.vendor_invoice_number_norm,
           b.issuer_tax_id, b.issuer_name, b.bill_date, b.received_on, b.due_date, b.currency, b.category,
           b.description, b.net_minor, b.vat_minor, b.rc_vat_minor, b.total_minor, b.allocated_minor, b.cleared_minor,
           b.settled_externally_minor, b.wht_tax_code, b.early_discount_minor, b.early_discount_until, b.source,
           remap_id(b.e_invoice_document_id, target), b.evidence_status, null, null, b.on_hold, b.hold_reason,
           b.consignment_ref, b.duplicate_suspects, b.policy_flags, remap_id(b.created_by, target),
           remap_id(b.submitted_by, target), b.submitted_at, remap_id(b.approval_request_id, target), b.approved_on,
           remap_id(b.final_approver_id, target), b.return_note, b.rejection_reason, b.voided_on,
           remap_id(b.voided_by, target), b.void_reason, null, b.paid_on, b.version, b.created_at
    from payables.bill b
    where b.tenant_id = seed;
    update payables.bill t
    set related_bill_id = remap_id(b.related_bill_id, target)
    from payables.bill b
    where b.tenant_id = seed
      and b.related_bill_id is not null
      and t.id = remap_id(b.id, target);
end
$fn$;

create function public.clone_payables_bill_line(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    insert into payables.bill_line (id, tenant_id, entity_id, bill_id, party_id, line_no, description, item_code,
                                    quantity, unit_price_minor, net_minor, tax_code, vat_rate_bp, vat_minor,
                                    rc_vat_minor, vat_treatment, account_id, account_code, cost_center,
                                    suggested_account_id, suggestion_source, expense_category, receipt_document_id,
                                    sku, cost_component, created_at)
    select remap_id(l.id, target), target, remap_id(l.entity_id, target), remap_id(l.bill_id, target),
           remap_id(l.party_id, target), l.line_no, l.description, l.item_code, l.quantity, l.unit_price_minor,
           l.net_minor, l.tax_code, l.vat_rate_bp, l.vat_minor, l.rc_vat_minor, l.vat_treatment,
           remap_id(l.account_id, target), l.account_code, l.cost_center, remap_id(l.suggested_account_id, target),
           l.suggestion_source, l.expense_category, remap_id(l.receipt_document_id, target), l.sku, l.cost_component,
           l.created_at
    from payables.bill_line l
    where l.tenant_id = seed;
end
$fn$;

create function public.clone_payables_payment_run(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    insert into payables.payment_run (id, tenant_id, entity_id, number, state, money_account_id, currency, proposed_on,
                                      value_date, horizon_business_days, horizon_date, floor_minor,
                                      projected_balance_minor, total_minor, transfer_total_minor, cheque_total_minor,
                                      payment_count, proposal, prepared_by, submitted_at, approval_request_id,
                                      approved_at, files, file_version, released_by, released_at, released_on,
                                      released_file_sha256, confirmed_on, cancelled_by, cancel_reason, version,
                                      created_at)
    select remap_id(r.id, target), target, remap_id(r.entity_id, target), r.number, r.state,
           remap_id(r.money_account_id, target), r.currency, r.proposed_on, r.value_date, r.horizon_business_days,
           r.horizon_date, r.floor_minor, r.projected_balance_minor, r.total_minor, r.transfer_total_minor,
           r.cheque_total_minor, r.payment_count, r.proposal, remap_id(r.prepared_by, target), r.submitted_at,
           remap_id(r.approval_request_id, target), r.approved_at, r.files, r.file_version,
           remap_id(r.released_by, target), r.released_at, r.released_on, r.released_file_sha256, r.confirmed_on,
           remap_id(r.cancelled_by, target), r.cancel_reason, r.version, r.created_at
    from payables.payment_run r
    where r.tenant_id = seed;
end
$fn$;

-- Ids inside allocations (billId) are remapped; proposal/files keep seed ids of documents (LEAD lane: remap if the
-- seed ever holds files).
create function public.clone_payables_payment(seed uuid, target uuid) returns void
    language plpgsql
    set search_path = public, pg_temp
as
$fn$
begin
    insert into payables.payment (id, tenant_id, entity_id, number, kind, method, state, party_id, refund_id, run_id,
                                  money_account_id, party_bank_account_id, currency, gross_minor, discount_minor,
                                  wht_minor, amount_minor, purpose, needed_by, cheque_number, cheque_date,
                                  end_to_end_id, requested_by, approval_request_id, approved_on, released_on, sent_at,
                                  presented_on, cleared_on, failed_on, failure_reason, match_group_id, allocations,
                                  advance_settled_minor, advance_returned_minor, version, created_at)
    select remap_id(p.id, target), target, remap_id(p.entity_id, target), p.number, p.kind, p.method, p.state,
           remap_id(p.party_id, target), remap_id(p.refund_id, target), remap_id(p.run_id, target),
           remap_id(p.money_account_id, target), remap_id(p.party_bank_account_id, target), p.currency, p.gross_minor,
           p.discount_minor, p.wht_minor, p.amount_minor, p.purpose, p.needed_by, p.cheque_number, p.cheque_date,
           p.end_to_end_id, remap_id(p.requested_by, target), remap_id(p.approval_request_id, target), p.approved_on,
           p.released_on, p.sent_at, p.presented_on, p.cleared_on, p.failed_on, p.failure_reason,
           remap_id(p.match_group_id, target),
           ledger_clone_remap_json(p.allocations, target),
           p.advance_settled_minor, p.advance_returned_minor, p.version, p.created_at
    from payables.payment p
    where p.tenant_id = seed;
    update payables.bill t
    set scheduled_run_id   = remap_id(b.scheduled_run_id, target),
        advance_payment_id = remap_id(b.advance_payment_id, target)
    from payables.bill b
    where b.tenant_id = seed
      and (b.scheduled_run_id is not null or b.advance_payment_id is not null)
      and t.id = remap_id(b.id, target);
end
$fn$;

revoke execute on function public.clone_payables_bill(uuid, uuid) from public;
revoke execute on function public.clone_payables_bill_line(uuid, uuid) from public;
revoke execute on function public.clone_payables_payment_run(uuid, uuid) from public;
revoke execute on function public.clone_payables_payment(uuid, uuid) from public;

insert into tenant_clone_step (ordinal, module, clone_fn) values
    (10000, 'payables', 'clone_payables_bill'),
    (10010, 'payables', 'clone_payables_bill_line'),
    (10020, 'payables', 'clone_payables_payment_run'),
    (10030, 'payables', 'clone_payables_payment');
