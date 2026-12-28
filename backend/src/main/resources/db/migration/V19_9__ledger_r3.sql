-- V19_9: ledger lane, R3 (docs/spec/r3.md 9.4, 15.5). The numbering lag of an entity: how many journals wait for a
-- number and since when. A timestamp, not an age: business SQL never reads the database clock (SPEC 1.2); the caller
-- subtracts it from AppClock. Entities without waiting journals have no row. Served by journal_unnumbered_idx.
create view ledger.v_numbering_lag with (security_invoker = true) as
select j.tenant_id,
       j.entity_id,
       count(*)          as unnumbered,
       min(j.created_at) as oldest_unnumbered_at
from ledger.journal j
where j.number is null
group by j.tenant_id, j.entity_id;
comment on view ledger.v_numbering_lag is
    'Journals waiting for their gapless number, per entity, and the creation time of the oldest (no row = no lag).';
grant select on ledger.v_numbering_lag to mizan_app;
