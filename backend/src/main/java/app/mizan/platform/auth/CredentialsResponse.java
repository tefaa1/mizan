package app.mizan.platform.auth;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * The answer of {@code POST /api/auth/credentials}: a challenge ({@code challengeId}, {@code enrollmentRequired},
 * for ENROL also {@code totpProvisioningUri} and {@code secretBase32}), a signed-in session ({@code userId},
 * {@code app}, {@code expiresAt}; the cookie is set) or a step-up ({@code stepUpUntil}).
 */
public record CredentialsResponse(
        String purpose,
        UUID userId,
        OffsetDateTime stepUpUntil,
        String totpProvisioningUri,
        String challengeId,
        Boolean enrollmentRequired,
        String secretBase32,
        String app,
        OffsetDateTime expiresAt) {

    static CredentialsResponse stepUp(UUID userId, OffsetDateTime until) {
        return new CredentialsResponse("STEP_UP", userId, until, null, null, null, null, null, null);
    }
}
