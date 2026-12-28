package app.mizan.commerce.support;

import java.util.Objects;

/**
 * A webhook or backfill record that commerce cannot apply as it is: a malformed body, an unknown party code, an unmapped
 * tax rate, an AWB of another order (docs/spec/commerce.md 8.1, "422 semantics"). The webhook job fails, retries and
 * ends DEAD with the inbox row FAILED, which surfaces in the platform replay view; fixing the data and replaying re-runs
 * the same code. {@link #code()} is a stable snake_case reason.
 */
public class CommerceRejected extends RuntimeException {

    private final String code;

    public CommerceRejected(String code, String message) {
        super(code + ": " + message);
        this.code = Objects.requireNonNull(code, "code");
    }

    public CommerceRejected(String code, String message, Throwable cause) {
        super(code + ": " + message, cause);
        this.code = Objects.requireNonNull(code, "code");
    }

    /** Stable reason, for example {@code unknown_party} or {@code unmapped_tax_rate}. */
    public String code() {
        return code;
    }
}
