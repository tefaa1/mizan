# ADR-005: Go-live and opening balances

- Status: accepted (R1 Finance-ops items; R2 adds the full trial balance for Books mode)

## Context
A merchant never starts from zero: parcels already sit at couriers, remittances are in transit and banks hold money.
Without a go-live path, the first courier statement floods the queue with UNKNOWN_SHIPMENT and the first bank
reconciliation shows the whole opening balance as unexplained.

## Decision
- Each legal entity has a `cut_over_date` and an OPENING period that ends the day before it; go-live state lives on
  `legal_entity.go_live_state`: NOT_STARTED -> IMPORTED -> TIED_OUT -> APPROVED -> POSTED (IMPORTED | TIED_OUT ->
  IMPORTED when a file is replaced).
- Go-live files arrive through **statement intake** like any other file (kinds OPENING_TB and OPENING_ITEMS), so they
  get the same dedupe, templates and oracle. Intake hands them to the ledger with the job
  `ledger.golive-file-published`.
- **Tie-outs** block posting: for every control account, the imported open items sum to its opening trial-balance line;
  every money account's opening balance equals the opening balance of its first statement after cut-over (checked again
  as STATEMENT_GAP when that statement is imported).
- The accountant prepares (`golive:prepare`) and submits; the finance manager approves through the GO_LIVE approval
  request; the approval submits the `GoLiveApproved` business event, which the system **OPENING ruleset** posts as one
  balanced journal per entity into the opening period, with open-item keys for every imported item. The opening period
  then closes. In Finance-ops mode the offset goes to "Opening balance clearing (system of record)", which is never
  exported.
- Orders dated before cut-over are imported as reference data (`reference_only`) and never post; their AWBs resolve to
  the imported open items, so the first statement after go-live clears pre-go-live AWBs with zero UNKNOWN_SHIPMENT.

## Consequences
- The R1 seed stops at IMPORTED so the tour can show the tie-outs and the approval.
- Events dated after cut-over may post before go-live is approved (they touch November periods only); the opening
  journal later completes the control balances.
