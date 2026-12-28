package app.mizan.banking.web;

/** Shared OpenAPI vocabulary of the banking controllers. */
final class BankingApi {

    /** One OpenAPI tag per module (SPEC 2.8). */
    static final String TAG = "Banking";

    static final String TAG_DESCRIPTION =
            "Money accounts, bank lines, matching and its review queue, bank rules and the reconciliation statement";

    /** Description of the If-Match header of the commands on versioned resources (SPEC 2.4). */
    static final String IF_MATCH = "The resource version as an entity tag, e.g. \"3\" (412 stale_version on a miss)";

    private BankingApi() {
    }
}
