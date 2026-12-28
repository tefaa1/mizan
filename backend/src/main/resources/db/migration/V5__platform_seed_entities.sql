-- Platform seed, part 2 (the tables are created in V4): the EG business calendar, the legal entity EG01, parties and the
-- approval policies of the fictional merchant. Ids follow V2's scheme (00000000-0000-0000-00XX-...).
-- Every holiday date is an estimate marked "verify per client" (SPEC 6.5); lunar dates move from year to year.

insert into business_calendar (id, tenant_id, code, name_en, name_ar, weekend_days, holiday_dates, holiday_names,
                               verify_note, created_at)
values ('00000000-0000-0000-0001-000000000001', '00000000-0000-0000-0000-000000000001', 'EG',
        'Egypt business calendar', 'تقويم أيام العمل في مصر', '{5,6}',
        array [
            -- 2026
            '2026-01-07', '2026-01-25', '2026-03-20', '2026-03-21', '2026-03-22', '2026-04-12', '2026-04-13',
            '2026-04-25', '2026-05-01', '2026-05-26', '2026-05-27', '2026-05-28', '2026-05-29', '2026-06-16',
            '2026-06-30', '2026-07-23', '2026-08-25', '2026-10-06',
            -- 2027
            '2027-01-07', '2027-01-25', '2027-03-09', '2027-03-10', '2027-03-11', '2027-04-25', '2027-05-01',
            '2027-05-02', '2027-05-16', '2027-05-17', '2027-05-18', '2027-05-19', '2027-06-06', '2027-06-30',
            '2027-07-23', '2027-08-15', '2027-10-06'
            ]::date[],
        '{
          "2026-01-07": {"en": "Coptic Christmas", "ar": "عيد الميلاد المجيد"},
          "2026-01-25": {"en": "January 25 Revolution and Police Day", "ar": "عيد ثورة 25 يناير وعيد الشرطة"},
          "2026-03-20": {"en": "Eid al-Fitr (estimate)", "ar": "عيد الفطر (تقديري)"},
          "2026-03-21": {"en": "Eid al-Fitr (estimate)", "ar": "عيد الفطر (تقديري)"},
          "2026-03-22": {"en": "Eid al-Fitr (estimate)", "ar": "عيد الفطر (تقديري)"},
          "2026-04-12": {"en": "Coptic Easter", "ar": "عيد القيامة المجيد"},
          "2026-04-13": {"en": "Sham El-Nessim", "ar": "شم النسيم"},
          "2026-04-25": {"en": "Sinai Liberation Day", "ar": "عيد تحرير سيناء"},
          "2026-05-01": {"en": "Labour Day", "ar": "عيد العمال"},
          "2026-05-26": {"en": "Arafat Day (estimate)", "ar": "وقفة عرفات (تقديري)"},
          "2026-05-27": {"en": "Eid al-Adha (estimate)", "ar": "عيد الأضحى (تقديري)"},
          "2026-05-28": {"en": "Eid al-Adha (estimate)", "ar": "عيد الأضحى (تقديري)"},
          "2026-05-29": {"en": "Eid al-Adha (estimate)", "ar": "عيد الأضحى (تقديري)"},
          "2026-06-16": {"en": "Islamic New Year (estimate)", "ar": "رأس السنة الهجرية (تقديري)"},
          "2026-06-30": {"en": "June 30 Revolution", "ar": "ذكرى ثورة 30 يونيو"},
          "2026-07-23": {"en": "July 23 Revolution Day", "ar": "عيد ثورة 23 يوليو"},
          "2026-08-25": {"en": "Prophet''s Birthday (estimate)", "ar": "المولد النبوي الشريف (تقديري)"},
          "2026-10-06": {"en": "Armed Forces Day", "ar": "عيد القوات المسلحة"},
          "2027-01-07": {"en": "Coptic Christmas", "ar": "عيد الميلاد المجيد"},
          "2027-01-25": {"en": "January 25 Revolution and Police Day", "ar": "عيد ثورة 25 يناير وعيد الشرطة"},
          "2027-03-09": {"en": "Eid al-Fitr (estimate)", "ar": "عيد الفطر (تقديري)"},
          "2027-03-10": {"en": "Eid al-Fitr (estimate)", "ar": "عيد الفطر (تقديري)"},
          "2027-03-11": {"en": "Eid al-Fitr (estimate)", "ar": "عيد الفطر (تقديري)"},
          "2027-04-25": {"en": "Sinai Liberation Day", "ar": "عيد تحرير سيناء"},
          "2027-05-01": {"en": "Labour Day", "ar": "عيد العمال"},
          "2027-05-02": {"en": "Coptic Easter (estimate)", "ar": "عيد القيامة المجيد (تقديري)"},
          "2027-05-16": {"en": "Arafat Day (estimate)", "ar": "وقفة عرفات (تقديري)"},
          "2027-05-17": {"en": "Eid al-Adha (estimate)", "ar": "عيد الأضحى (تقديري)"},
          "2027-05-18": {"en": "Eid al-Adha (estimate)", "ar": "عيد الأضحى (تقديري)"},
          "2027-05-19": {"en": "Eid al-Adha (estimate)", "ar": "عيد الأضحى (تقديري)"},
          "2027-06-06": {"en": "Islamic New Year (estimate)", "ar": "رأس السنة الهجرية (تقديري)"},
          "2027-06-30": {"en": "June 30 Revolution", "ar": "ذكرى ثورة 30 يونيو"},
          "2027-07-23": {"en": "July 23 Revolution Day", "ar": "عيد ثورة 23 يوليو"},
          "2027-08-15": {"en": "Prophet''s Birthday (estimate)", "ar": "المولد النبوي الشريف (تقديري)"},
          "2027-10-06": {"en": "Armed Forces Day", "ar": "عيد القوات المسلحة"}
        }'::jsonb,
        'Verify per client: holiday dates are estimates for the demo (lunar holidays move every year, and the government '
            || 'may move or add days off). Weekend Friday and Saturday.',
        '2026-01-04 07:50:00+02');

insert into legal_entity (id, tenant_id, code, name_en, name_ar, country_pack, mode, functional_currency, time_zone,
                          calendar_id, cut_over_date, opening_period_end, go_live_state, settings, created_at)
values ('00000000-0000-0000-0004-000000000001', '00000000-0000-0000-0000-000000000001', 'EG01',
        'Sahra Botanicals Egypt (fictional)', 'صحراء بوتانيكالز مصر (شركة وهمية)', 'EG', 'FINANCE_OPS', 'EGP',
        'Africa/Cairo', '00000000-0000-0000-0001-000000000001', date '2026-11-01', date '2026-10-31', 'NOT_STARTED',
        '{}', '2026-01-04 07:51:00+02');

update tenant
set primary_entity_id = '00000000-0000-0000-0004-000000000001'
where id = '00000000-0000-0000-0000-000000000001';

-- Parties. Couriers and aggregators are PROVIDER parties (settlement adds their contracts); the two portal personas have
-- their party (employee, supplier) linked to their user.
insert into party (id, tenant_id, kind, code, name_en, name_ar, tax_id, email, user_id, manager_user_id, created_at)
values
    ('00000000-0000-0000-0005-000000000001', '00000000-0000-0000-0000-000000000001', 'PROVIDER', 'SWIFT',
     'Swift Courier (fictional)', 'سويفت للشحن (شركة وهمية)', null, 'settlements@swift-courier.example', null, null,
     '2026-01-04 07:52:00+02'),
    ('00000000-0000-0000-0005-000000000002', '00000000-0000-0000-0000-000000000001', 'PROVIDER', 'NILE',
     'Nile Express (fictional)', 'نايل إكسبريس (شركة وهمية)', null, 'finance@nile-express.example', null, null,
     '2026-01-04 07:52:01+02'),
    ('00000000-0000-0000-0005-000000000003', '00000000-0000-0000-0000-000000000001', 'PROVIDER', 'SHIPHUB',
     'ShipHub (fictional)', 'شيب هب (شركة وهمية)', null, 'payouts@shiphub.example', null, null,
     '2026-01-04 07:52:02+02'),
    ('00000000-0000-0000-0005-000000000004', '00000000-0000-0000-0000-000000000001', 'PROVIDER', 'LOTUS',
     'Lotus Riders (fictional)', 'لوتس رايدرز (شركة وهمية)', null, 'accounts@lotus-riders.example', null, null,
     '2026-01-04 07:52:03+02'),
    ('00000000-0000-0000-0005-000000000005', '00000000-0000-0000-0000-000000000001', 'PROVIDER', 'CANAL',
     'Canal Post (fictional)', 'كانال بوست (شركة وهمية)', null, 'cod@canal-post.example', null, null,
     '2026-01-04 07:52:04+02'),
    ('00000000-0000-0000-0005-000000000011', '00000000-0000-0000-0000-000000000001', 'BANK', 'PCB',
     'Pyramid Commercial Bank (fictional)', 'بنك الهرم التجاري (بنك وهمي)', null, null, null, null,
     '2026-01-04 07:52:05+02'),
    ('00000000-0000-0000-0005-000000000012', '00000000-0000-0000-0000-000000000001', 'BANK', 'DTB',
     'Delta Trust Bank (fictional)', 'بنك دلتا ترست (بنك وهمي)', null, null, null, null,
     '2026-01-04 07:52:06+02'),
    ('00000000-0000-0000-0005-000000000021', '00000000-0000-0000-0000-000000000001', 'TAX_AUTHORITY', 'ETA',
     'Egyptian Tax Authority', 'مصلحة الضرائب المصرية', null, null, null, null,
     '2026-01-04 07:52:07+02'),
    ('00000000-0000-0000-0005-000000000031', '00000000-0000-0000-0000-000000000001', 'EMPLOYEE', 'EMP-YKAMEL',
     'Youssef Kamel', 'يوسف كامل', null, 'youssef.kamel@sahra-botanicals.example',
     '00000000-0000-0000-0002-000000000008', '00000000-0000-0000-0002-000000000001',
     '2026-01-04 07:52:08+02'),
    ('00000000-0000-0000-0005-000000000041', '00000000-0000-0000-0000-000000000001', 'SUPPLIER', 'DELTA-PKG',
     'Delta Packaging (fictional)', 'دلتا للتغليف (شركة وهمية)', null, 'mahmoud.ezz@delta-packaging.example',
     '00000000-0000-0000-0002-000000000009', null,
     '2026-01-04 07:52:09+02');

-- Approval policies of EG01, version 1, proposed by the finance manager and approved by the owner. A level applies when
-- the amount exceeds the previous level's maxAmountMinor; below autoApproveCeilingMinor a request is approved at once.
insert into approval_policy (id, tenant_id, entity_id, subject_type, version, effective_from, effective_to, state, rules,
                             proposed_by, approved_by, created_at)
select p.id::uuid, '00000000-0000-0000-0000-000000000001', '00000000-0000-0000-0004-000000000001', p.subject_type, 1,
       date '2026-11-01', null, 'ACTIVE', p.rules::jsonb,
       '00000000-0000-0000-0002-000000000002', '00000000-0000-0000-0002-000000000001', '2026-10-20 10:00:00+02'
from (values
          ('00000000-0000-0000-0006-000000000001', 'MATCH',
           '{"levels": [{"level": 1, "permission": "matches:approve"}], "autoApproveCeilingMinor": 50000000}'),
          ('00000000-0000-0000-0006-000000000002', 'WRITE_OFF',
           '{"levels": [{"level": 1, "permission": "writeoffs:approve", "maxAmountMinor": 500000},'
               || ' {"level": 2, "permission": "approvals:final"}]}'),
          ('00000000-0000-0000-0006-000000000003', 'GO_LIVE',
           '{"levels": [{"level": 1, "permission": "golive:approve"}]}'),
          ('00000000-0000-0000-0006-000000000004', 'SPOT_CHECK',
           '{"levels": [{"level": 1, "permission": "intake:spotcheck"}]}'),
          ('00000000-0000-0000-0006-000000000005', 'STATEMENT_REVISION',
           '{"levels": [{"level": 1, "permission": "statements:approve-revision"}]}'),
          ('00000000-0000-0000-0006-000000000006', 'ROLE_GRANT',
           '{"levels": [{"level": 1, "permission": "grants:approve"}]}'),
          ('00000000-0000-0000-0006-000000000007', 'LUMP_SUM_ALLOCATION',
           '{"levels": [{"level": 1, "permission": "claims:accept-rejection"}]}')
     ) as p (id, subject_type, rules);
