package app.mizan.disputes.web;

/** OpenAPI texts shared by the disputes controllers (one tag per module, SPEC 2.8). */
final class DisputesOpenApi {

    static final String TAG = "Disputes";

    static final String TAG_DESCRIPTION =
            "Exceptions, claims against couriers, evidence packs, recoveries and write-off requests (SPEC 5.7)";

    static final String IF_MATCH =
            "The version of the resource from its last read, as an entity tag: \"<version>\" (SPEC 2.4). "
                    + "412 stale_version when it changed in the meantime.";

    static final String IDEMPOTENCY_KEY =
            "Client-chosen key of this command (SPEC 2.4): a retry with the same key and body replays the first "
                    + "response; the same key with another body answers 422 idempotency_key_reused.";

    private DisputesOpenApi() {
    }
}
