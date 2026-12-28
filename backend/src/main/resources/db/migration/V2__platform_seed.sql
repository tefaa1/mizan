-- Platform seed: the fictional merchant that every demo sandbox is cloned from (tenant, users, role grants).
-- V5 adds its business calendar, legal entity, parties and approval policies (their tables are created in V4).
--
-- Nothing here is ever modified by the running application. A sandbox is a copy made by
-- platform_clone_tenant(seed, target, name) (V1), with remapped ids. Business modules add their own seed rows for the
-- same tenant in their own migrations or seed builders, plus a clone step in tenant_clone_step.
--
-- Fixed, readable ids (00000000-0000-0000-00XX-...):
--   tenant       00000000-0000-0000-0000-000000000001
--   calendar     00000000-0000-0000-0001-0000000000NN   (V5)
--   users        00000000-0000-0000-0002-0000000000NN   (NN = persona number; 10 = the platform system user)
--   role grants  00000000-0000-0000-0003-0000000000NN   (NN = the grantee's persona number)
--   entities     00000000-0000-0000-0004-0000000000NN   (V5)
--   parties      00000000-0000-0000-0005-0000000000NN   (V5)
--   policies     00000000-0000-0000-0006-0000000000NN   (V5)
--
-- Personas (docs/PRODUCT.md section 2): seven back-office roles and two portal personas. Every person and the company are
-- fictional; emails use the reserved .example domain. Role grants follow SPEC 3.4; the portal personas (employee,
-- supplier) get theirs in R2a and cannot sign in until then.
--
-- The business date is pinned two business days after the last seeded month (November 2026): Wednesday 2 December 2026.
--
-- Like every migration, this runs as the owner role, which bypasses row-level security (V1 checks it).

insert into tenant (id, name, kind, as_of_date, settings)
values ('00000000-0000-0000-0000-000000000001', 'Sahra Botanicals (fictional)', 'SEED', date '2026-12-02', '{}');

-- created_at is fixed and ascending so the persona list has a stable order (back office first, then portal).
insert into app_user (id, tenant_id, persona_key, display_name, title, email, locale, app, description, created_at) values
    ('00000000-0000-0000-0002-000000000001', '00000000-0000-0000-0000-000000000001',
     'owner', 'Laila Farouk', 'Founder and CFO', 'laila.farouk@sahra-botanicals.example', 'en', 'backoffice',
     'Checks cash at banks, at couriers and in transit, reads margins, and gives the final approval on large payments, write-offs and control changes.',
     '2026-01-04 08:00:00+02'),
    ('00000000-0000-0000-0002-000000000002', '00000000-0000-0000-0000-000000000001',
     'finance_manager', 'Tarek Mansour', 'Finance Manager', 'tarek.mansour@sahra-botanicals.example', 'en', 'backoffice',
     'Runs the close and the VAT return, reviews matches and claims, and approves within limits.',
     '2026-01-04 08:01:00+02'),
    ('00000000-0000-0000-0002-000000000003', '00000000-0000-0000-0000-000000000001',
     'accountant', 'Nadia Helmy', 'Accountant', 'nadia.helmy@sahra-botanicals.example', 'en', 'backoffice',
     'Codes bills and journals, prepares payment runs and runs the go-live imports. Never approves her own work.',
     '2026-01-04 08:02:00+02'),
    ('00000000-0000-0000-0002-000000000004', '00000000-0000-0000-0000-000000000001',
     'analyst', 'Amir Saleh', 'Finance-ops Analyst', 'amir.saleh@sahra-botanicals.example', 'en', 'backoffice',
     'Imports courier and bank statements, maps new layouts, works the matching workbench and raises claims.',
     '2026-01-04 08:03:00+02'),
    ('00000000-0000-0000-0002-000000000005', '00000000-0000-0000-0000-000000000001',
     'treasurer', 'Rania Gaber', 'Treasurer', 'rania.gaber@sahra-botanicals.example', 'en', 'backoffice',
     'Releases approved payment files, issues advances and keeps the cash box and its counts.',
     '2026-01-04 08:04:00+02'),
    ('00000000-0000-0000-0002-000000000006', '00000000-0000-0000-0000-000000000001',
     'auditor', 'Hossam Fikry', 'External Auditor', 'hossam.fikry@audit-partners.example', 'en', 'backoffice',
     'Read-only and time-boxed: samples journals, traces them to source documents and exports evidence.',
     '2026-01-04 08:05:00+02'),
    ('00000000-0000-0000-0002-000000000007', '00000000-0000-0000-0000-000000000001',
     'admin', 'Dina Wahba', 'Tenant Admin', 'dina.wahba@sahra-botanicals.example', 'en', 'backoffice',
     'Configures users, connectors and calendars. Can never approve anything.',
     '2026-01-04 08:06:00+02'),
    ('00000000-0000-0000-0002-000000000008', '00000000-0000-0000-0000-000000000001',
     'employee', 'Youssef Kamel', 'Marketing Lead', 'youssef.kamel@sahra-botanicals.example', 'en', 'portal',
     'Requests cash advances, uploads receipts and submits expense claims; approves his team''s claims as line manager.',
     '2026-01-04 08:07:00+02'),
    ('00000000-0000-0000-0002-000000000009', '00000000-0000-0000-0000-000000000001',
     'supplier', 'Mahmoud Ezz', 'Delta Packaging (fictional supplier)', 'mahmoud.ezz@delta-packaging.example', 'en', 'portal',
     'Uploads invoices, tracks approvals and payments, and reads the statement of account.',
     '2026-01-04 08:08:00+02');

-- The platform's own account: grants made by the seed and by system processes name it as granted_by. It is inactive,
-- so nobody can sign in as it, and the persona list never shows it.
insert into app_user (id, tenant_id, persona_key, display_name, title, email, locale, app, description, active,
                      created_at)
values ('00000000-0000-0000-0002-000000000010', '00000000-0000-0000-0000-000000000001',
        'system', 'Mizan platform', 'System account', 'system@sahra-botanicals.example', 'en', 'backoffice',
        'The platform itself: seeds role grants and runs scheduled work. Not a person; cannot sign in.', false,
        '2026-01-04 07:59:00+02');

-- One grant per back-office persona, for every legal entity (entity_ids null). The auditor's engagement is time-boxed.
insert into role_grant (id, tenant_id, user_id, role, entity_ids, valid_from, valid_to, granted_by, state, created_at)
values
    ('00000000-0000-0000-0003-000000000001', '00000000-0000-0000-0000-000000000001',
     '00000000-0000-0000-0002-000000000001', 'owner', null, date '2026-01-01', null,
     '00000000-0000-0000-0002-000000000010', 'ACTIVE', '2026-01-04 08:10:00+02'),
    ('00000000-0000-0000-0003-000000000002', '00000000-0000-0000-0000-000000000001',
     '00000000-0000-0000-0002-000000000002', 'finance_manager', null, date '2026-01-01', null,
     '00000000-0000-0000-0002-000000000010', 'ACTIVE', '2026-01-04 08:10:00+02'),
    ('00000000-0000-0000-0003-000000000003', '00000000-0000-0000-0000-000000000001',
     '00000000-0000-0000-0002-000000000003', 'accountant', null, date '2026-01-01', null,
     '00000000-0000-0000-0002-000000000010', 'ACTIVE', '2026-01-04 08:10:00+02'),
    ('00000000-0000-0000-0003-000000000004', '00000000-0000-0000-0000-000000000001',
     '00000000-0000-0000-0002-000000000004', 'analyst', null, date '2026-01-01', null,
     '00000000-0000-0000-0002-000000000010', 'ACTIVE', '2026-01-04 08:10:00+02'),
    ('00000000-0000-0000-0003-000000000005', '00000000-0000-0000-0000-000000000001',
     '00000000-0000-0000-0002-000000000005', 'treasurer', null, date '2026-01-01', null,
     '00000000-0000-0000-0002-000000000010', 'ACTIVE', '2026-01-04 08:10:00+02'),
    ('00000000-0000-0000-0003-000000000006', '00000000-0000-0000-0000-000000000001',
     '00000000-0000-0000-0002-000000000006', 'auditor', null, date '2026-11-01', date '2027-06-30',
     '00000000-0000-0000-0002-000000000010', 'ACTIVE', '2026-01-04 08:10:00+02'),
    ('00000000-0000-0000-0003-000000000007', '00000000-0000-0000-0000-000000000001',
     '00000000-0000-0000-0002-000000000007', 'admin', null, date '2026-01-01', null,
     '00000000-0000-0000-0002-000000000010', 'ACTIVE', '2026-01-04 08:10:00+02');
