package app.mizan.reporting.web;

/** Shared OpenAPI vocabulary of the reporting controllers. */
final class ReportingApiDocs {

    /** One OpenAPI tag per module (SPEC 2.8). */
    static final String TAG = "Reporting";

    static final String TAG_DESCRIPTION =
            "Cockpit, COD waterfall, cash-at-courier aging, statements of account, reconciliation status, "
                    + "summarized-journal exports with their tie-out and the journal feed";

    static final String PERIOD_PATTERN = "^(OPENING|[0-9]{4}-(0[1-9]|1[0-2]))$";

    private ReportingApiDocs() {
    }
}
