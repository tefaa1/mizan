-- V169: KSA seed rows (docs/spec/r2c.md 2.1; PLAT lane): calendar KSA, entity SA01 (BOOKS, SAR, not primary), parties
-- c01-c0d, SA01 approval policies c01-c14 (R1 1-7, R2a 201-208, R2b 301-305; EGP thresholds / 12.5, whole SAR) and the
-- SALLA_MOCK and FX_MOCK connectors. SA01's chart, go-live and module rows come from the seed builder.

insert into business_calendar (id, tenant_id, code, name_en, name_ar, weekend_days, holiday_dates, holiday_names,
                               verify_note, created_at)
select '00000000-0000-0000-0001-000000000002', '00000000-0000-0000-0000-000000000001', 'KSA',
       'Saudi Arabia business calendar', 'تقويم أيام العمل في السعودية', '{5,6}',
       array(select d::date from jsonb_object_keys(h.names) as d order by d),
       h.names, 'Lunar holiday dates are estimates; verify per client.', '2026-08-20 08:00:00+03'
from (select $json$
{
  "2026-02-22": {"en": "Founding Day", "ar": "يوم التأسيس"},
  "2026-03-19": {"en": "Eid al-Fitr (estimate)", "ar": "عيد الفطر (تقديري)"},
  "2026-03-20": {"en": "Eid al-Fitr (estimate)", "ar": "عيد الفطر (تقديري)"},
  "2026-03-21": {"en": "Eid al-Fitr (estimate)", "ar": "عيد الفطر (تقديري)"},
  "2026-03-22": {"en": "Eid al-Fitr (estimate)", "ar": "عيد الفطر (تقديري)"},
  "2026-03-23": {"en": "Eid al-Fitr (estimate)", "ar": "عيد الفطر (تقديري)"},
  "2026-05-25": {"en": "Arafat Day (estimate)", "ar": "يوم عرفة (تقديري)"},
  "2026-05-26": {"en": "Eid al-Adha (estimate)", "ar": "عيد الأضحى (تقديري)"},
  "2026-05-27": {"en": "Eid al-Adha (estimate)", "ar": "عيد الأضحى (تقديري)"},
  "2026-05-28": {"en": "Eid al-Adha (estimate)", "ar": "عيد الأضحى (تقديري)"},
  "2026-05-29": {"en": "Eid al-Adha (estimate)", "ar": "عيد الأضحى (تقديري)"},
  "2026-09-23": {"en": "National Day", "ar": "اليوم الوطني"},
  "2027-02-22": {"en": "Founding Day", "ar": "يوم التأسيس"},
  "2027-03-09": {"en": "Eid al-Fitr (estimate)", "ar": "عيد الفطر (تقديري)"},
  "2027-03-10": {"en": "Eid al-Fitr (estimate)", "ar": "عيد الفطر (تقديري)"},
  "2027-03-11": {"en": "Eid al-Fitr (estimate)", "ar": "عيد الفطر (تقديري)"},
  "2027-03-12": {"en": "Eid al-Fitr (estimate)", "ar": "عيد الفطر (تقديري)"},
  "2027-05-15": {"en": "Arafat Day (estimate)", "ar": "يوم عرفة (تقديري)"},
  "2027-05-16": {"en": "Eid al-Adha (estimate)", "ar": "عيد الأضحى (تقديري)"},
  "2027-05-17": {"en": "Eid al-Adha (estimate)", "ar": "عيد الأضحى (تقديري)"},
  "2027-05-18": {"en": "Eid al-Adha (estimate)", "ar": "عيد الأضحى (تقديري)"},
  "2027-05-19": {"en": "Eid al-Adha (estimate)", "ar": "عيد الأضحى (تقديري)"},
  "2027-09-23": {"en": "National Day", "ar": "اليوم الوطني"}
}$json$::jsonb as names) h;

insert into legal_entity (id, tenant_id, code, name_en, name_ar, country_pack, mode, functional_currency, time_zone,
                          calendar_id, cut_over_date, opening_period_end, go_live_state, settings, created_at)
values ('00000000-0000-0000-0004-000000000002', '00000000-0000-0000-0000-000000000001', 'SA01',
        'Sahra Botanicals Arabia (fictional)', 'صحراء بوتانيكالز العربية (شركة وهمية)', 'KSA', 'BOOKS', 'SAR',
        'Asia/Riyadh', '00000000-0000-0000-0001-000000000002', date '2026-09-01', date '2026-08-31', 'NOT_STARTED',
        '{"vatNumber": "311223344500003", "numberingPrefix": "SA01", "dimensions": ["channel", "region"]}',
        '2026-08-20 08:01:00+03');

insert into party (id, tenant_id, kind, code, name_en, name_ar, tax_id, created_at)
select p.id::uuid, '00000000-0000-0000-0000-000000000001', p.kind, p.code, p.name_en, p.name_ar, p.tax_id,
       timestamptz '2026-08-20 08:02:00+03' + (p.n * interval '1 second')
from (values
          (1, '00000000-0000-0000-0005-000000000c01', 'PROVIDER', 'SALLA', 'Salla-shaped platform wallet (mock provider)',
           'محفظة منصة على نمط سلة (مزود تجريبي)', null),
          (2, '00000000-0000-0000-0005-000000000c02', 'PROVIDER', 'FALCON', 'Falcon Express KSA (fictional)',
           'فالكون إكسبرس السعودية (شركة وهمية)', null),
          (3, '00000000-0000-0000-0005-000000000c03', 'PROVIDER', 'NAJM', 'Najm Parcels (fictional)',
           'نجم للطرود (شركة وهمية)', null),
          (4, '00000000-0000-0000-0005-000000000c04', 'PROVIDER', 'SOUQLY',
           'Souqly marketplace (noon-shaped mock, fictional)', 'سوقلي (سوق إلكتروني وهمي)', null),
          (5, '00000000-0000-0000-0005-000000000c05', 'PROVIDER', 'KEMETPAY', 'Kemet Pay card gateway (mock, fictional)',
           'كيميت باي لبوابات الدفع (وهمية)', null),
          (6, '00000000-0000-0000-0005-000000000c06', 'PROVIDER', 'SAHL', 'Sahl Instalments (BNPL mock, fictional)',
           'سهل للتقسيط (وهمية)', null),
          (7, '00000000-0000-0000-0005-000000000c07', 'BANK', 'NNB', 'Najd National Bank (fictional)',
           'بنك نجد الوطني (بنك وهمي)', null),
          (8, '00000000-0000-0000-0005-000000000c08', 'BANK', 'ALX', 'Alexandria Merchant Bank (fictional)',
           'بنك الإسكندرية التجاري (بنك وهمي)', null),
          (9, '00000000-0000-0000-0005-000000000c09', 'TAX_AUTHORITY', 'ZATCA', 'Zakat, Tax and Customs Authority',
           'هيئة الزكاة والضريبة والجمارك', null),
          (10, '00000000-0000-0000-0005-000000000c0a', 'SUPPLIER', 'REDSEA-FRT', 'Red Sea Freight Lines (fictional)',
           'خطوط البحر الأحمر للشحن (شركة وهمية)', '300123456700003'),
          (11, '00000000-0000-0000-0005-000000000c0b', 'SUPPLIER', 'JED-CLEAR', 'Jeddah Clearance Co. (fictional)',
           'شركة جدة للتخليص (شركة وهمية)', '300987654300003'),
          (12, '00000000-0000-0000-0005-000000000c0c', 'SUPPLIER', 'NAJD-PKG', 'Najd Packaging (fictional)',
           'نجد للتغليف (شركة وهمية)', '310555666700003'),
          (13, '00000000-0000-0000-0005-000000000c0d', 'SUPPLIER', 'SAHRA-EG',
           'Sahra Botanicals Egypt (fictional), export desk', 'صحراء بوتانيكالز مصر، قسم التصدير (شركة وهمية)', null)
     ) as p (n, id, kind, code, name_en, name_ar, tax_id);

-- Landed-cost vendors (r2c 3.4): the cost component of their bills, booked to inventory by default.
update party
set settings = jsonb_build_object('costComponent', case code when 'REDSEA-FRT' then 'FREIGHT' else 'CLEARANCE' end,
                                  'payables', jsonb_build_object('defaultAccountCode', 'INVENTORY'))
where tenant_id = '00000000-0000-0000-0000-000000000001'
  and code in ('REDSEA-FRT', 'JED-CLEAR');

-- SA01 approval policies: copies of the EG01 policies with SAR thresholds (EGP / 12.5, whole SAR).
create function pg_temp.sar(rules jsonb) returns jsonb
    language sql
as
$fn$
select jsonb_strip_nulls(rules
           || jsonb_build_object('levels', (select jsonb_agg(case
                                                                 when l ? 'maxAmountMinor' and l -> 'maxAmountMinor' <> 'null'::jsonb
                                                                     then l || jsonb_build_object('maxAmountMinor',
                                                                     round((l ->> 'maxAmountMinor')::numeric / 1250) * 100)
                                                                 else l end order by ord)
                                            from jsonb_array_elements(rules -> 'levels') with ordinality as x(l, ord)))
           || case
                  when rules ? 'autoApproveCeilingMinor' and (rules ->> 'autoApproveCeilingMinor')::numeric > 0
                      then jsonb_build_object('autoApproveCeilingMinor',
                                              round((rules ->> 'autoApproveCeilingMinor')::numeric / 1250) * 100)
                  else '{}'::jsonb end)
$fn$;

insert into approval_policy (id, tenant_id, entity_id, subject_type, version, effective_from, effective_to, state, rules,
                             proposed_by, approved_by, created_at)
select m.target::uuid, p.tenant_id, '00000000-0000-0000-0004-000000000002', p.subject_type, 1, date '2026-09-01', null,
       'ACTIVE', pg_temp.sar(p.rules), p.proposed_by, p.approved_by, '2026-08-25 10:00:00+03'
from (values
          ('00000000-0000-0000-0006-000000000001', '00000000-0000-0000-0006-000000000c01'),
          ('00000000-0000-0000-0006-000000000002', '00000000-0000-0000-0006-000000000c02'),
          ('00000000-0000-0000-0006-000000000003', '00000000-0000-0000-0006-000000000c03'),
          ('00000000-0000-0000-0006-000000000004', '00000000-0000-0000-0006-000000000c04'),
          ('00000000-0000-0000-0006-000000000005', '00000000-0000-0000-0006-000000000c05'),
          ('00000000-0000-0000-0006-000000000006', '00000000-0000-0000-0006-000000000c06'),
          ('00000000-0000-0000-0006-000000000007', '00000000-0000-0000-0006-000000000c07'),
          ('00000000-0000-0000-0006-000000000201', '00000000-0000-0000-0006-000000000c08'),
          ('00000000-0000-0000-0006-000000000202', '00000000-0000-0000-0006-000000000c09'),
          ('00000000-0000-0000-0006-000000000203', '00000000-0000-0000-0006-000000000c0a'),
          ('00000000-0000-0000-0006-000000000204', '00000000-0000-0000-0006-000000000c0b'),
          ('00000000-0000-0000-0006-000000000205', '00000000-0000-0000-0006-000000000c0c'),
          ('00000000-0000-0000-0006-000000000206', '00000000-0000-0000-0006-000000000c0d'),
          ('00000000-0000-0000-0006-000000000207', '00000000-0000-0000-0006-000000000c0e'),
          ('00000000-0000-0000-0006-000000000208', '00000000-0000-0000-0006-000000000c0f'),
          ('00000000-0000-0000-0006-000000000301', '00000000-0000-0000-0006-000000000c10'),
          ('00000000-0000-0000-0006-000000000302', '00000000-0000-0000-0006-000000000c11'),
          ('00000000-0000-0000-0006-000000000303', '00000000-0000-0000-0006-000000000c12'),
          ('00000000-0000-0000-0006-000000000304', '00000000-0000-0000-0006-000000000c13'),
          ('00000000-0000-0000-0006-000000000305', '00000000-0000-0000-0006-000000000c14')
     ) as m (source, target)
         join approval_policy p on p.id = m.source::uuid;

insert into connector (id, tenant_id, kind, code, name, state, config, created_at)
values ('00000000-0000-0000-0007-000000000c01', '00000000-0000-0000-0000-000000000001', 'SALLA_MOCK', 'SAHRA-SALLA',
        'Sahra KSA store (Salla-shaped mock)', 'ACTIVE',
        '{"storeDomain": "sahra-ksa.example", "currency": "SAR", "entityId": "00000000-0000-0000-0004-000000000002", "providerCode": "SALLA"}',
        '2026-08-20 08:03:00+03'),
       ('00000000-0000-0000-0007-000000000c02', '00000000-0000-0000-0000-000000000001', 'FX_MOCK', 'FX-FEED',
        'FX rates (mock feed)', 'ACTIVE', '{}', '2026-08-20 08:03:01+03');
