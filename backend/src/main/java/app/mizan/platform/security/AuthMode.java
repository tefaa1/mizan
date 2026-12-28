package app.mizan.platform.security;

import com.fasterxml.jackson.annotation.JsonValue;
import java.util.Locale;

/**
 * The authentication mode, {@code app.auth.mode} (ADR-015; the same switch in Sanf, Mizan and Tasyeer).
 *
 * <ul>
 *   <li>{@link #DEMO} (the default): one-click persona logins on disposable sandboxes, the demo endpoints
 *       ({@code /api/demo/*}), the sandbox pool and the business-clock control.</li>
 *   <li>{@link #PROD}: none of those beans and routes is registered (their paths answer 404 like any unknown route), and
 *       startup fails if persona logins are enabled anyway. R1 has no other login, so {@code prod} is a locked-down
 *       profile until R2a adds invited local accounts.</li>
 * </ul>
 */
public enum AuthMode {

    DEMO,
    PROD;

    /** The wire and configuration form: {@code demo} or {@code prod} ({@code GET /api/meta/auth}). */
    @JsonValue
    public String setting() {
        return name().toLowerCase(Locale.ROOT);
    }
}
