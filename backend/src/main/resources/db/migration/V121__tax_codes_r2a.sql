-- V121: withholding tax codes (docs/spec/r2a.md 2.5). Tax codes are tenant rows installed from resources
-- (tax/eg-tax-codes.json) by the tax lane; this file widens the kind list and makes the codes portal reference data.
-- TAX lane: add EG-OUT-OF-SCOPE, EG-WHT-1, EG-WHT-3, EG-WHT-5 to the resource (r2-contracts-notes gap G-T1).
alter table tax.tax_code drop constraint tax_code_kind_check;
alter table tax.tax_code add constraint tax_code_kind_check
    check (kind in ('OUTPUT', 'INPUT', 'INPUT_PENDING', 'EXEMPT', 'REVERSE_CHARGE', 'WITHHOLDING'));
select platform_enable_portal_reference('tax.tax_code');
