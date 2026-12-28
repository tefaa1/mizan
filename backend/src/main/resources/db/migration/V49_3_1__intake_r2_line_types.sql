-- V49_3_1: line types of the R2 statement kinds (docs/spec/r2a.md 2.8, r2b.md 3.5, r2c.md 3.3). The R1 kinds keep
-- theirs; WALLET, PAYOUT and MARKETPLACE lines carry their own type (COD_CREDIT, CAPTURE, SALE, ...), the other R2
-- kinds one type each (CARD uses CREDIT and DEBIT like BANK).
alter table intake.statement_line drop constraint statement_line_line_type_check;
alter table intake.statement_line add constraint statement_line_line_type_check
    check (line_type in ('PARCEL', 'ADJUSTMENT', 'CREDIT', 'DEBIT', 'RESPONSE', 'TB', 'PENDING_COD',
                         'REMITTANCE_IN_TRANSIT', 'PROVIDER_PAYABLE', 'BANK_BALANCE',
                         'COUNT', 'PAYROLL', 'BALANCE', 'STOCK', 'DOCUMENT', 'SPEND',
                         'COD_CREDIT', 'PAYMENT_CREDIT', 'FEE', 'PAYOUT', 'CARRY_FORWARD_DEFICIT',
                         'CAPTURE', 'REFUND', 'CHARGEBACK', 'CHARGEBACK_REVERSAL', 'CHARGEBACK_FEE',
                         'SALE', 'RETURN', 'REIMBURSEMENT', 'RESERVE_HELD', 'RESERVE_RELEASED', 'CARRY_FORWARD'));

-- Issued e-receipts come from the tenant's own e-receipt portal export (r2b 11.5 EG_ERECEIPTS_CSV_V1, a built-in
-- template with no counterparty): the statement carries no counterparty, like a cash count.
alter table intake.statement drop constraint statement_counterparty_check,
    add constraint statement_counterparty_check check (
        kind in ('OPENING_TB', 'OPENING_ITEMS', 'CASH_COUNT', 'PAYROLL', 'STOCK_SNAPSHOT', 'ISSUED_DOCUMENTS')
        or counterparty_party_id is not null);
