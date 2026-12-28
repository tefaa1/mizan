package app.mizan.platform.security;

import app.mizan.platform.web.DomainException;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import org.springframework.http.HttpStatus;

/**
 * Step-up check (r2a 6.1, r2-integration 6.2): a command that needs a fresh second factor calls {@link #require()}; it
 * refuses with 403 {@code step_up_required} (member {@code maxAgeSeconds} 300) unless the session's {@code sua} claim is
 * younger than five minutes. The session gets {@code sua} from {@code POST /api/auth/credentials} purpose STEP_UP.
 * Wall-clock time: an authentication fact, not a business date.
 */
public final class StepUp {

    public static final Duration WINDOW = Duration.ofMinutes(5);
    public static final URI TYPE = URI.create("/problems/step-up-required");

    private StepUp() {
    }

    /** True when the current session stepped up within {@link #WINDOW}. */
    public static boolean recent() {
        return SessionClaims.current()
                .map(SessionClaims::stepUpAt)
                .map(at -> !at.isBefore(Instant.now().minus(WINDOW)))
                .orElse(false);
    }

    /** Throws 403 {@code step_up_required} unless {@link #recent()}. */
    public static void require() {
        if (!recent()) {
            throw required();
        }
    }

    public static DomainException required() {
        return new DomainException(TYPE, "step_up_required",
                "Confirm it is you: enter the 6-digit code of your authenticator app.", HttpStatus.FORBIDDEN,
                Map.of("maxAgeSeconds", WINDOW.toSeconds()));
    }
}
