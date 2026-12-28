package app.mizan.close.web;

/**
 * Contract DTO of the R2 contracts phase (docs/spec/r2-contracts-notes.md); the owning lane may add members.
 */
public record PeriodTransitionRequest(
        String to,
        String reason) {
}
