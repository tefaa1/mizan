-- V79_7: recoveries posted by a statement (docs/spec/r2c.md 2.9). R1's exception_item_type_check already lists
-- GATEWAY_FEE_MISMATCH and CHARGEBACK. OPS lane: clone_disputes_recovery must copy posted_by.
alter table disputes.recovery
    add column posted_by text not null default 'CLAIM_RECOVERED',
    add constraint recovery_posted_by_check check (posted_by in ('CLAIM_RECOVERED', 'STATEMENT'));
