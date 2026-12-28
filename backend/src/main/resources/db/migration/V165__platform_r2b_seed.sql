-- V165: R2b approval policies 301-305 of EG01 in the going-live SEED tenant (docs/spec/r2b.md 6.7; PLAT lane).
insert into approval_policy (id, tenant_id, entity_id, subject_type, version, effective_from, effective_to, state, rules,
                             proposed_by, approved_by, created_at)
select p.id::uuid, '00000000-0000-0000-0000-000000000001', '00000000-0000-0000-0004-000000000001', p.subject_type, 1,
       date '2026-11-01', null, 'ACTIVE', p.rules::jsonb,
       '00000000-0000-0000-0002-000000000002', '00000000-0000-0000-0002-000000000001', '2026-10-25 11:00:00+02'
from (values
          ('00000000-0000-0000-0006-000000000301', 'MANUAL_JOURNAL',
           '{"levels": [{"level": 1, "permission": "journals:approve", "maxAmountMinor": 25000000}, {"level": 2, "permission": "approvals:final"}]}'),
          ('00000000-0000-0000-0006-000000000302', 'INVENTORY_TRUE_UP',
           '{"levels": [{"level": 1, "permission": "journals:approve", "maxAmountMinor": 5000000}, {"level": 2, "permission": "approvals:final"}]}'),
          ('00000000-0000-0000-0006-000000000303', 'CLOSE_WAIVER',
           '{"levels": [{"level": 1, "permission": "approvals:final"}]}'),
          ('00000000-0000-0000-0006-000000000304', 'PERIOD_REOPEN',
           '{"levels": [{"level": 1, "permission": "approvals:final"}], "stepUp": true}'),
          ('00000000-0000-0000-0006-000000000305', 'RULESET_ACTIVATION',
           '{"levels": [{"level": 1, "permission": "approvals:final"}]}')
     ) as p (id, subject_type, rules);
