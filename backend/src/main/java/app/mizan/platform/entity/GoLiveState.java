package app.mizan.platform.entity;

/**
 * Where a legal entity stands in its go-live ({@code legal_entity.go_live_state}): opening files imported, tied out to
 * the trial balance, approved, posted. The ledger module drives the transitions through
 * {@link LegalEntities#setGoLiveState}.
 */
public enum GoLiveState {
    NOT_STARTED,
    IMPORTED,
    TIED_OUT,
    APPROVED,
    POSTED
}
