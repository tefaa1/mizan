-- V73: disputes (lane C), build phase. Changes to V70 that the build phase needs (docs/spec/disputes.md, section 16).
--
-- An exception may carry no money (orchestrator decision of the build phase): settlement raises UNKNOWN_SHIPMENT,
-- WEIGHT_BAND_DISPUTE and STATEMENT_DOES_NOT_FOOT, banking raises STATEMENT_GAP and SHORT_REMITTANCE, sometimes with an
-- exposure of 0. Such an exception is informational: nothing is claimable (a claim line needs claimed_minor > 0), it
-- never expires and never shows in the expiring queue; a user dismisses it once handled.
alter table disputes.exception_item drop constraint exception_item_exposure_check;
alter table disputes.exception_item add constraint exception_item_exposure_check
    check (exposure_minor >= 0 and exposure_vat_minor >= 0 and exposure_vat_minor <= exposure_minor);
