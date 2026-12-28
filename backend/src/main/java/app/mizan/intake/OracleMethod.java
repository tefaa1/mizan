package app.mizan.intake;

/**
 * The oracle tier that verified a file's lines ({@code v_import_file.oracle_method}, {@code v_statement.oracle_method};
 * docs/spec/intake.md section 5). Tiers are tried in this order; the first that applies and passes decides.
 */
public enum OracleMethod {

    /** Tier 1: every total the footer or summary declares equals the total computed from the lines (VERIFIED). */
    SUMMARY_TOTALS,
    /**
     * Tier 2 (REMITTANCE): the computed net equals one credit of a published bank statement and the declared line
     * count equals the parsed count (VERIFIED).
     */
    BANK_CREDIT_AND_COUNT,
    /**
     * Tier 3: the per-row identity holds on at least 99.5% of the rows (UNVERIFIED): publishable only after a 5-row
     * SPOT_CHECK approved by someone other than the template author.
     */
    ROW_IDENTITY,
    /**
     * Go-live files (OPENING_TB, OPENING_ITEMS): structural checks (an opening TB must balance); the amounts are
     * verified by the ledger's go-live tie-outs, which block the opening journal (VERIFIED).
     */
    GOLIVE_TIE_OUT,
    /**
     * R2a: lines Mizan computed itself (payroll and cash-count statements built from entered data); nothing to tie out
     * (VERIFIED). The INT lane wires it (docs/spec/r2a.md).
     */
    COMPUTED;

    /** Whether a file verified by this method needs a spot check before it is published. */
    public boolean requiresSpotCheck() {
        return this == ROW_IDENTITY;
    }
}
