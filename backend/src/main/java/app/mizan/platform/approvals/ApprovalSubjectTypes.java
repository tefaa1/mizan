package app.mizan.platform.approvals;

/**
 * The subject types of release 1 ({@code approval_policy.subject_type}, {@code approval_request.subject_type}), each
 * with a seeded policy per entity and one {@link ApprovalSubjectHandler} in the module that owns the subject.
 */
public final class ApprovalSubjectTypes {

    /** A bank match proposal (banking); {@code matches:approve}, auto-approved below the entity's ceiling. */
    public static final String MATCH = "MATCH";

    /** Writing off an exception (disputes); {@code writeoffs:approve}, then {@code approvals:final} above 5,000 EGP. */
    public static final String WRITE_OFF = "WRITE_OFF";

    /** Posting the opening balances of an entity (ledger); {@code golive:approve}. */
    public static final String GO_LIVE = "GO_LIVE";

    /** The five-row spot check of a parsed file (intake); {@code intake:spotcheck}, not by the template author. */
    public static final String SPOT_CHECK = "SPOT_CHECK";

    /** Publishing a revision of a BANKED statement (intake); {@code statements:approve-revision}. */
    public static final String STATEMENT_REVISION = "STATEMENT_REVISION";

    /** A role grant (platform); {@code grants:approve}. */
    public static final String ROLE_GRANT = "ROLE_GRANT";

    /** Allocating a lump-sum recovery across claim lines (disputes); {@code claims:accept-rejection}. */
    public static final String LUMP_SUM_ALLOCATION = "LUMP_SUM_ALLOCATION";

    /** A supplier invoice, credit or debit note (payables, R2a); {@code bills:approve}. */
    public static final String BILL = "BILL";

    /** An employee expense claim (payables, R2a); line manager, then {@code spend:approve}. */
    public static final String EXPENSE_CLAIM = "EXPENSE_CLAIM";

    /** An employee advance (payables, R2a); line manager, then {@code spend:approve}. */
    public static final String ADVANCE = "ADVANCE";

    /** A payment run (payables, R2a); {@code runs:approve}. */
    public static final String PAYMENT_RUN = "PAYMENT_RUN";

    /** A payment outside bills and runs (payables, R2a); {@code spend:approve}. */
    public static final String PAYMENT = "PAYMENT";

    /** A payee bank account (platform, R2a); VERIFY by {@code bankaccounts:verify}, then {@code bankaccounts:approve}. */
    public static final String BANK_ACCOUNT = "BANK_ACCOUNT";

    /** A customer refund (commerce, R2a); {@code refunds:approve}. */
    public static final String REFUND = "REFUND";

    /** A cash count variance (banking, R2a); {@code cashvariance:approve}. */
    public static final String CASH_VARIANCE = "CASH_VARIANCE";

    /** A manual journal (ledger, R2b); {@code journals:approve}. */
    public static final String MANUAL_JOURNAL = "MANUAL_JOURNAL";

    /** The month-end inventory true-up (close, R2b). */
    public static final String INVENTORY_TRUE_UP = "INVENTORY_TRUE_UP";

    /** Waiving a close task (close, R2b); the owner. */
    public static final String CLOSE_WAIVER = "CLOSE_WAIVER";

    /** Reopening a closed period (close, R2b); step-up. */
    public static final String PERIOD_REOPEN = "PERIOD_REOPEN";

    /** Activating a custom posting ruleset (postingrules, R2b). */
    public static final String RULESET_ACTIVATION = "RULESET_ACTIVATION";

    private ApprovalSubjectTypes() {
    }
}
