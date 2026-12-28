package app.mizan.intake.web;

/** Texts shared by intake's OpenAPI annotations. */
public final class IntakeOpenApi {

    public static final String TAG = "Statement intake";
    public static final String TAG_DESCRIPTION = "Import center, template mapper and statements (SPEC 5.4)";

    public static final String IDEMPOTENCY_KEY = "Idempotency-Key";
    public static final String IDEMPOTENCY_KEY_DESCRIPTION = "A fresh UUID per upload; a retry with the same key and the same "
            + "file replays the first answer, the same key with another file answers 422 idempotency_key_reused";
    public static final String IF_MATCH_DESCRIPTION = "The ETag (version) the client last read; 428 if_match_required "
            + "without it, 412 stale_version when the resource changed since";

    private IntakeOpenApi() {
    }
}
