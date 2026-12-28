-- V162: R2a platform seed rows (docs/spec/r2a.md 9.1-9.3; PLAT lane). Ids follow r2-integration 2.2.
-- Decision D-PL5 (docs/spec/r2-lane-plat-notes.md): EG01 keeps mode FINANCE_OPS here; the R2a seed builder switches it to
-- BOOKS through the entity-settings API (allowed while go-live is IMPORTED), so R1 module tests that run on the
-- migration seed keep their R1 mode. Bank accounts are inserted by the seed builder (PayeeBankAccounts.importOpening),
-- never here: their IBANs are encrypted with the deployment's data key.

-- Personas 11 and 12 (portal), after persona 09 in the persona list.
insert into app_user (id, tenant_id, persona_key, display_name, title, email, locale, app, description, created_at) values
    ('00000000-0000-0000-0002-000000000011', '00000000-0000-0000-0000-000000000001',
     'employee2', 'Salma Adel', 'Content Specialist', 'salma.adel@sahra-botanicals.example', 'en', 'portal',
     'Requests advances and submits expense claims; reports to Youssef Kamel.', '2026-01-04 08:09:00+02'),
    ('00000000-0000-0000-0002-000000000012', '00000000-0000-0000-0000-000000000001',
     'supplier2', 'Hany Samir', 'Cairo Print House (fictional supplier)', 'hany.samir@cairo-print.example', 'en',
     'portal', 'Changes bank details, uploads invoices and tracks payments.', '2026-01-04 08:10:00+02');

-- Portal grants (every entity) and the treasurer's time-boxed delegation to the accountant.
insert into role_grant (id, tenant_id, user_id, role, entity_ids, valid_from, valid_to, granted_by, state, created_at)
values
    ('00000000-0000-0000-0003-000000000008', '00000000-0000-0000-0000-000000000001',
     '00000000-0000-0000-0002-000000000008', 'employee', null, date '2026-11-01', null,
     '00000000-0000-0000-0002-000000000010', 'ACTIVE', '2026-10-30 10:00:00+02'),
    ('00000000-0000-0000-0003-000000000009', '00000000-0000-0000-0000-000000000001',
     '00000000-0000-0000-0002-000000000009', 'supplier', null, date '2026-11-01', null,
     '00000000-0000-0000-0002-000000000010', 'ACTIVE', '2026-10-30 10:00:00+02'),
    ('00000000-0000-0000-0003-000000000011', '00000000-0000-0000-0000-000000000001',
     '00000000-0000-0000-0002-000000000011', 'employee', null, date '2026-11-01', null,
     '00000000-0000-0000-0002-000000000010', 'ACTIVE', '2026-10-30 10:00:00+02'),
    ('00000000-0000-0000-0003-000000000012', '00000000-0000-0000-0000-000000000001',
     '00000000-0000-0000-0002-000000000012', 'supplier', null, date '2026-11-01', null,
     '00000000-0000-0000-0002-000000000010', 'ACTIVE', '2026-10-30 10:00:00+02');
insert into role_grant (id, tenant_id, user_id, role, entity_ids, valid_from, valid_to, amount_cap_minor, granted_by,
                        state, created_at, delegate_of_user_id, note)
values ('00000000-0000-0000-0003-000000000201', '00000000-0000-0000-0000-000000000001',
        '00000000-0000-0000-0002-000000000003', 'treasurer', array ['00000000-0000-0000-0004-000000000001']::uuid[],
        date '2026-11-29', date '2026-12-10', 20000000, '00000000-0000-0000-0002-000000000010', 'ACTIVE',
        '2026-11-28 09:00:00+02', '00000000-0000-0000-0002-000000000005',
        'Cover for treasury tasks during the December payroll week');

-- Parties.
insert into party (id, tenant_id, kind, code, name_en, name_ar, tax_id, email, user_id, manager_user_id, settings,
                   created_at)
values
    ('00000000-0000-0000-0005-000000000201', '00000000-0000-0000-0000-000000000001', 'PROVIDER', 'OWN-RIDERS',
     'Sahra Riders (own riders)', 'مندوبو صحراء (توصيل ذاتي)', null, null, null, null, '{}',
     '2026-10-30 10:00:00+02'),
    ('00000000-0000-0000-0005-000000000202', '00000000-0000-0000-0000-000000000001', 'TAX_AUTHORITY', 'SI-AUTH',
     'Social insurance authority (payee)', 'هيئة التأمينات الاجتماعية (جهة سداد)', null, null, null, null,
     '{"payables": {"defaultMethod": "TRANSFER", "priority": 1, "currency": "EGP"}}', '2026-10-30 10:00:01+02'),
    ('00000000-0000-0000-0005-000000000211', '00000000-0000-0000-0000-000000000001', 'EMPLOYEE', 'EMP-SADEL',
     'Salma Adel', 'سلمى عادل', null, 'salma.adel@sahra-botanicals.example',
     '00000000-0000-0000-0002-000000000011', '00000000-0000-0000-0002-000000000008',
     '{"payables": {"paymentTermsDays": 0, "termsBasis": "CALENDAR", "defaultMethod": "TRANSFER", "whtTaxCode": null, "priority": 1, "defaultTaxCode": "EG-OUT-OF-SCOPE", "currency": "EGP", "resident": true, "etaRegistered": false, "onHold": false, "holdReason": null}}',
     '2026-10-30 10:00:02+02'),
    ('00000000-0000-0000-0005-000000000221', '00000000-0000-0000-0000-000000000001', 'SUPPLIER', 'CAIRO-PRINT',
     'Cairo Print House (fictional)', 'دار القاهرة للطباعة (شركة وهمية)', '311300562',
     'hany.samir@cairo-print.example', '00000000-0000-0000-0002-000000000012', null,
     '{"payables": {"paymentTermsDays": 14, "termsBasis": "CALENDAR", "defaultMethod": "TRANSFER", "whtTaxCode": "EG-WHT-3", "priority": 3, "defaultAccountCode": "PRINTING", "defaultTaxCode": "EG-VAT-14", "currency": "EGP", "resident": true, "etaRegistered": true, "onHold": false, "holdReason": null, "callbackPhone": "+20 2 2789 1122", "category": "PRINTING"}}',
     '2026-10-30 10:00:03+02'),
    ('00000000-0000-0000-0005-000000000222', '00000000-0000-0000-0000-000000000001', 'SUPPLIER', 'ALEX-GLASS',
     'Alexandria Glass Works (fictional)', 'مصنع الإسكندرية للزجاج (شركة وهمية)', '311400673', null, null, null,
     '{"payables": {"paymentTermsDays": 7, "termsBasis": "CALENDAR", "defaultMethod": "CHEQUE", "chequeDate": "DUE_DATE", "whtTaxCode": "EG-WHT-1", "priority": 1, "defaultAccountCode": "INVENTORY", "defaultTaxCode": "EG-VAT-14", "currency": "EGP", "resident": true, "etaRegistered": true, "onHold": false, "holdReason": null, "callbackPhone": "+20 3 4567 8901", "category": "INVENTORY"}}',
     '2026-10-30 10:00:04+02'),
    ('00000000-0000-0000-0005-000000000223', '00000000-0000-0000-0000-000000000001', 'SUPPLIER', 'ORBIT-ADS',
     'Orbit Ads Ltd (fictional, non-resident)', 'أوربت آدز المحدودة (شركة وهمية غير مقيمة)', null, null, null, null,
     '{"payables": {"paymentTermsDays": 0, "termsBasis": "CALENDAR", "defaultMethod": "CARD", "whtTaxCode": null, "priority": 5, "defaultAccountCode": "MARKETING_ADS", "defaultTaxCode": "EG-RC-14", "currency": "USD", "resident": false, "etaRegistered": false, "onHold": false, "holdReason": null, "category": "MARKETING"}}',
     '2026-10-30 10:00:05+02'),
    ('00000000-0000-0000-0005-000000000224', '00000000-0000-0000-0000-000000000001', 'SUPPLIER', 'MAADI-OFFICE',
     'Maadi Office Supplies (fictional)', 'المعادي للأدوات المكتبية (شركة وهمية)', '311600895', null, null, null,
     '{"payables": {"paymentTermsDays": 30, "termsBasis": "CALENDAR", "defaultMethod": "TRANSFER", "whtTaxCode": "EG-WHT-1", "priority": 6, "defaultAccountCode": "OFFICE_SUPPLIES", "defaultTaxCode": "EG-VAT-14", "currency": "EGP", "resident": true, "etaRegistered": true, "onHold": false, "holdReason": null, "category": "OFFICE"}}',
     '2026-10-30 10:00:06+02'),
    ('00000000-0000-0000-0005-000000000225', '00000000-0000-0000-0000-000000000001', 'SUPPLIER', 'GIZA-LAB',
     'Giza Testing Lab (fictional)', 'معمل الجيزة للتحاليل (شركة وهمية)', '311500784', null, null, null,
     '{"payables": {"paymentTermsDays": 14, "termsBasis": "CALENDAR", "defaultMethod": "TRANSFER", "whtTaxCode": "EG-WHT-5", "priority": 4, "defaultAccountCode": "PROFESSIONAL_FEES", "defaultTaxCode": "EG-VAT-10-PRO", "currency": "EGP", "resident": true, "etaRegistered": true, "onHold": false, "holdReason": null, "category": "PROFESSIONAL_SERVICES"}}',
     '2026-10-30 10:00:07+02');

update party
set tax_id   = '311200451',
    settings = settings || '{"payables": {"paymentTermsDays": 7, "termsBasis": "CALENDAR", "defaultMethod": "TRANSFER", "whtTaxCode": "EG-WHT-1", "priority": 2, "defaultAccountCode": "PACKAGING_SUPPLIES", "defaultTaxCode": "EG-VAT-14", "currency": "EGP", "resident": true, "etaRegistered": true, "onHold": false, "holdReason": null, "callbackPhone": "+20 2 2345 6789", "category": "PACKAGING"}}'::jsonb
where id = '00000000-0000-0000-0005-000000000041';
update party
set settings = settings || '{"payables": {"paymentTermsDays": 0, "termsBasis": "CALENDAR", "defaultMethod": "TRANSFER", "whtTaxCode": null, "priority": 1, "defaultTaxCode": "EG-OUT-OF-SCOPE", "currency": "EGP", "resident": true, "etaRegistered": false, "onHold": false, "holdReason": null}}'::jsonb
where id = '00000000-0000-0000-0005-000000000031';
update party
set settings = settings || '{"payables": {"defaultMethod": "TRANSFER", "priority": 1, "currency": "EGP"}}'::jsonb
where id = '00000000-0000-0000-0005-000000000021';

-- EG01 settings (r2a 9.2).
update legal_entity
set settings = settings || $json$
{
  "taxRegistrationNumber": "200100100",
  "commerce": {"returnWindowDays": 14},
  "payables": {"whtMinBaseMinor": 30000, "bankChangeCoolingOffBusinessDays": 2, "payrollPayDay": 3,
               "payrollTaxDueDay": 15, "costCenters": ["OPS", "MKT", "FIN", "CS"],
               "categoryAccounts": {"PACKAGING": "PACKAGING_SUPPLIES", "INVENTORY": "INVENTORY",
                                    "MARKETING": "MARKETING_ADS", "PRINTING": "PRINTING", "TRAVEL": "TRAVEL_LOCAL",
                                    "MEALS": "MEALS", "OFFICE": "OFFICE_SUPPLIES",
                                    "SOFTWARE": "SOFTWARE_SUBSCRIPTIONS",
                                    "PROFESSIONAL_SERVICES": "PROFESSIONAL_FEES", "RENT": "RENT_EXPENSE",
                                    "OTHER": "SUSPENSE"}},
  "expensePolicy": {"advanceMaxMinor": 1000000, "receiptRequiredAboveMinor": 5000,
                    "dailyMaxMinor": {"MEALS": 50000, "TRAVEL": 100000}, "claimWithinDays": 30,
                    "categories": ["TRAVEL", "MEALS", "MARKETING", "OFFICE", "PACKAGING", "OTHER"]}
}$json$::jsonb
where id = '00000000-0000-0000-0004-000000000001';

-- Approval policies 201-208 (r2a 9.3).
insert into approval_policy (id, tenant_id, entity_id, subject_type, version, effective_from, effective_to, state, rules,
                             proposed_by, approved_by, created_at)
select p.id::uuid, '00000000-0000-0000-0000-000000000001', '00000000-0000-0000-0004-000000000001', p.subject_type, 1,
       date '2026-11-01', null, 'ACTIVE',
       p.rules::jsonb || '{"autoApproveCeilingMinor": 0, "reminders": {"remindAfterBusinessDays": 2, "escalateAfterBusinessDays": 4, "escalateToPermission": "approvals:final"}}'::jsonb,
       '00000000-0000-0000-0002-000000000002', '00000000-0000-0000-0002-000000000001', '2026-10-25 10:00:00+02'
from (values
          ('00000000-0000-0000-0006-000000000201', 'BILL',
           '{"levels": [{"level": 1, "permission": "bills:approve", "maxAmountMinor": 10000000}, {"level": 2, "permission": "approvals:final"}], "categories": {"PROFESSIONAL_SERVICES": [{"level": 1, "permission": "bills:approve", "maxAmountMinor": 2500000}, {"level": 2, "permission": "approvals:final"}]}}'),
          ('00000000-0000-0000-0006-000000000202', 'EXPENSE_CLAIM',
           '{"levels": [{"level": 1, "kind": "LINE_MANAGER", "fallbackPermission": "spend:approve", "maxAmountMinor": 0}, {"level": 2, "permission": "spend:approve", "maxAmountMinor": 2500000}, {"level": 3, "permission": "approvals:final"}]}'),
          ('00000000-0000-0000-0006-000000000203', 'ADVANCE',
           '{"levels": [{"level": 1, "kind": "LINE_MANAGER", "fallbackPermission": "spend:approve", "maxAmountMinor": 0}, {"level": 2, "permission": "spend:approve", "maxAmountMinor": 2500000}, {"level": 3, "permission": "approvals:final"}]}'),
          ('00000000-0000-0000-0006-000000000204', 'PAYMENT_RUN',
           '{"levels": [{"level": 1, "permission": "runs:approve", "maxAmountMinor": 50000000}, {"level": 2, "permission": "approvals:final"}]}'),
          ('00000000-0000-0000-0006-000000000205', 'PAYMENT',
           '{"levels": [{"level": 1, "permission": "runs:approve", "maxAmountMinor": 10000000}, {"level": 2, "permission": "approvals:final"}]}'),
          ('00000000-0000-0000-0006-000000000206', 'BANK_ACCOUNT',
           '{"levels": [{"level": 1, "kind": "VERIFY", "permission": "bankaccounts:verify", "evidence": ["callBackNumber", "calledAt"]}, {"level": 2, "permission": "bankaccounts:approve", "stepUp": true}]}'),
          ('00000000-0000-0000-0006-000000000207', 'REFUND',
           '{"levels": [{"level": 1, "permission": "refunds:approve", "maxAmountMinor": 300000}, {"level": 2, "permission": "approvals:final"}]}'),
          ('00000000-0000-0000-0006-000000000208', 'CASH_VARIANCE',
           '{"levels": [{"level": 1, "permission": "cashvariance:approve", "maxAmountMinor": 50000}, {"level": 2, "permission": "approvals:final"}]}')
     ) as p (id, subject_type, rules);

-- The ETA e-invoicing mock (needs no secret).
insert into connector (id, tenant_id, kind, code, name, state, config, created_at)
values ('00000000-0000-0000-0007-000000000201', '00000000-0000-0000-0000-000000000001', 'ETA_MOCK', 'ETA-EG01',
        'Egyptian Tax Authority e-invoicing (mock)', 'ACTIVE',
        '{"entityId": "00000000-0000-0000-0004-000000000001", "taxpayerId": "200100100", "baseUrl": "/mock/eta", "clientId": "mizan-demo", "receivedSyncedThrough": "2026-12-01"}',
        '2026-10-30 10:00:00+02');
