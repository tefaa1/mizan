package app.mizan.platform.auth;

/**
 * {@code POST /api/auth/credentials} (r2a 6.3 P1), typed by {@code purpose}: {@code LOGIN} {@code {email, password}}
 * then {@code {challengeId, totpCode}}; {@code ENROL} {@code {inviteToken, password}} then {@code {challengeId,
 * totpCode}}; {@code STEP_UP} {@code {totpCode}}.
 */
public record CredentialsRequest(
        String purpose,
        String email,
        String password,
        String totpCode,
        String inviteToken,
        String challengeId) {
}
