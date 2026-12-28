package app.mizan.intake;

/**
 * What an ADJUSTMENT line of a remittance statement is ({@link RemittanceLine#adjustmentKind()}). Settlement carries it
 * into {@code RemittanceVerified.adjustments[].kind} (SPEC 4.3).
 */
public enum AdjustmentKind {
    /** The courier pays back an accepted claim through the statement (disputes' STATEMENT_ADJUSTMENT recovery). */
    CLAIM_RECOVERY,
    /** The courier offsets an amount the merchant owes it (a provider payable) against the remittance. */
    PROVIDER_AP_OFFSET,
    /** Any other correction, penalty or deduction. */
    OTHER
}
