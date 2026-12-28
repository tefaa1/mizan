-- V61: the deferred match-group checks of V60 run as their owner (found by the seed builder's clone spike).
--
-- banking.match_group_check() and banking.bank_line_check() back DEFERRABLE INITIALLY DEFERRED constraint triggers. A
-- deferred trigger fires at commit with the privileges of the session user, not of the function that wrote the row.
-- When the sandbox pool clones a seed that holds match groups, the rows are written inside platform_clone_tenant()
-- (SECURITY DEFINER) but checked at commit as mizan_cloner, which has no USAGE on schema banking: every clone failed
-- with "permission denied for schema banking". As SECURITY DEFINER the checks read the group they are given by id,
-- whoever commits; they still raise on an unbalanced group or a line outside its group (23514). EXECUTE stays revoked
-- from PUBLIC (V60); triggers need no EXECUTE grant.
alter function banking.match_group_check() security definer;
alter function banking.bank_line_check() security definer;
