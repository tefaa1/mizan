-- V160: a cut-over starts a calendar month, and the OPENING period ends the day before it (fixer finding M6).
-- The ledger creates the OPENING period from the 1st of the opening end's month and the first REGULAR period as the
-- whole month of the cut-over date (JdbcLedgerSetup). With a mid-month cut-over (cut-over 2026-11-15, opening end
-- 2026-11-14) both periods covered 1-14 November, and PeriodRouter booked a pre-cut-over document of 10 November into
-- the regular November period as current instead of late against OPENING (ledger.md 9.5, 15.3). R1 has no endpoint
-- that sets these dates (seed and migrations only), so the rule is a constraint.
alter table legal_entity
    add constraint legal_entity_cut_over_month_start_check check (
        cut_over_date is null
        or (extract(day from cut_over_date) = 1
            and (opening_period_end is null or opening_period_end = cut_over_date - 1)));
