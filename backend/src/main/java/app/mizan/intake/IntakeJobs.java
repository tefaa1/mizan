package app.mizan.intake;

/**
 * Job types of SPEC 4.2 that involve intake: the ones intake handles ({@link #PROCESS_FILE},
 * {@link #TRANSITION_STATEMENT}) and the ones intake enqueues when it publishes a statement (one per consuming
 * module, see {@link StatementKind#publishJobType()}).
 */
public final class IntakeJobs {

    /** Intake's file pipeline: scan, template lookup, parse, oracle, publish. Payload {@link ProcessFile}. */
    public static final String PROCESS_FILE = "intake.process-file";

    /**
     * Moves a published statement to its next state; enqueued by settlement, banking, disputes and ledger, handled by
     * intake. Payload {@link TransitionStatement}.
     */
    public static final String TRANSITION_STATEMENT = "intake.transition-statement";

    /** Enqueued by intake when a REMITTANCE or WALLET statement is published. Payload {@link StatementPublished}. */
    public static final String SETTLEMENT_PROCESS_STATEMENT = "settlement.process-statement";

    /** Enqueued by intake when a BANK statement is published. Payload {@link StatementPublished}. */
    public static final String BANKING_PROCESS_STATEMENT = "banking.process-statement";

    /** Enqueued by intake when a COURIER_RESPONSE statement is published. Payload {@link StatementPublished}. */
    public static final String DISPUTES_PROCESS_RESPONSE = "disputes.process-response";

    /** Enqueued by intake when an OPENING_TB or OPENING_ITEMS file is published. Payload {@link StatementPublished}. */
    public static final String LEDGER_GOLIVE_FILE_PUBLISHED = "ledger.golive-file-published";

    /** R2a: PAYROLL statements (payables submits PayrollImported). */
    public static final String PAYABLES_PROCESS_PAYROLL = "payables.process-payroll";

    /** R2b: STOCK_SNAPSHOT statements (close records the inventory true-up input). */
    public static final String CLOSE_PROCESS_STOCK_SNAPSHOT = "close.process-stock-snapshot";

    /** R2b: ISSUED_DOCUMENTS statements (tax output-document coverage). */
    public static final String TAX_PROCESS_ISSUED_DOCUMENTS = "tax.process-issued-documents";

    /** R2c: AD_SPEND statements (profitability allocates the spend). */
    public static final String PROFITABILITY_PROCESS_AD_SPEND = "profitability.process-ad-spend";

    /**
     * R2c: a statement settlement processes reached POSTED (its charges count from then on). Payload
     * {@link StatementPosted}; profitability recomputes the orders it charges.
     */
    public static final String PROFITABILITY_STATEMENT_POSTED = "profitability.statement-posted";

    private IntakeJobs() {
    }
}
