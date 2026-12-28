-- R2b P3 (LED lane): a PROPOSED version carries its requested effective_from (the MZ023 guard of V24_5 reads it);
-- R1's check allowed a date only on ACTIVE and SUPERSEDED rows. REJECTED rows clear it again.
alter table posting.posting_ruleset drop constraint posting_ruleset_effective_check;
alter table posting.posting_ruleset add constraint posting_ruleset_effective_check check (
    (state not in ('ACTIVE', 'SUPERSEDED', 'PROPOSED') or effective_from is not null)
        and (state in ('ACTIVE', 'SUPERSEDED', 'PROPOSED') or effective_from is null)
        and (effective_to is null or effective_to >= effective_from)
        and (state = 'SUPERSEDED' or effective_to is null));
