package app.mizan.payables.web;

/**
 * Contract DTO of the R2 contracts phase (docs/spec/r2-contracts-notes.md); the owning lane may add members.
 */
public record BillTransitionRequest(
        String to,
        String reason,
        Boolean acknowledgeDuplicates,
        String note) {
}
