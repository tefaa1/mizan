package app.mizan.platform.auth;

import app.mizan.platform.audit.Actor;
import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.demo.SessionIssuer;
import app.mizan.platform.security.AuthProperties;
import app.mizan.platform.security.FieldCipher;
import app.mizan.platform.security.SessionCookies;
import app.mizan.platform.security.SessionUser;
import app.mizan.platform.security.StepUp;
import app.mizan.platform.tenancy.TenantContext;
import app.mizan.platform.web.DomainException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Prod-mode login and enrolment and step-up in both modes (r2a 6.1, 6.3 P1). Challenges are single-use, in memory,
 * 5 minutes. Rate limits are in-memory buckets per instance: login 5 per minute per email and address, step-up 5 per
 * 5 minutes per user.
 */
@Service
class CredentialsService {

    static final String TOTP_FIELD = "app_user.totp_secret";
    private static final Duration CHALLENGE_TTL = Duration.ofMinutes(5);

    private enum Kind { LOGIN, ENROL }

    private record Challenge(Kind kind, UUID tenantId, UUID userId, byte[] newSecret, String passwordHash,
            Instant expiresAt) {
    }

    private record UserTotp(String persona, String email, byte[] ciphertext, Long lastStep) {
    }

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final FieldCipher cipher;
    private final SessionIssuer issuer;
    private final SessionCookies cookies;
    private final AuditLog audit;
    private final boolean demoMode;
    private final Map<String, Challenge> challenges = new ConcurrentHashMap<>();
    private final Map<String, Deque<Instant>> buckets = new ConcurrentHashMap<>();

    CredentialsService(JdbcClient jdbc, PlatformTransactionManager transactions, FieldCipher cipher,
            SessionIssuer issuer, SessionCookies cookies, AuditLog audit, AuthProperties auth) {
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(transactions);
        this.cipher = cipher;
        this.issuer = issuer;
        this.cookies = cookies;
        this.audit = audit;
        this.demoMode = auth.demo();
    }

    CredentialsResponse handle(CredentialsRequest request, HttpServletRequest http, HttpServletResponse response) {
        String purpose = request.purpose() == null ? "" : request.purpose().strip().toUpperCase(Locale.ROOT);
        return switch (purpose) {
            case "STEP_UP" -> stepUp(request, http, response);
            case "LOGIN", "ENROL" -> {
                if (demoMode) {
                    throw new DomainException("not_found", "Password sign-in exists only in prod auth mode.",
                            HttpStatus.NOT_FOUND);
                }
                yield request.challengeId() != null ? complete(request, http, response)
                        : "LOGIN".equals(purpose) ? login(request, http) : enrol(request);
            }
            default -> throw DomainException.badRequest("invalid_purpose", "purpose is LOGIN, ENROL or STEP_UP.");
        };
    }

    // --- step-up ---------------------------------------------------------------------------------------------------

    private CredentialsResponse stepUp(CredentialsRequest request, HttpServletRequest http,
            HttpServletResponse response) {
        SessionUser user = SessionUser.current().orElseThrow(() -> new DomainException("unauthenticated",
                "Sign in first.", HttpStatus.UNAUTHORIZED));
        rateLimit("step-up:" + user.userId(), 5, Duration.ofMinutes(5));
        Instant now = Instant.now();
        UUID tenantId = TenantContext.require();
        UserTotp totp = tx.execute(status -> userTotp(tenantId, user.userId()));
        byte[] secret = totp.ciphertext() != null ? cipher.decrypt(TOTP_FIELD, totp.ciphertext())
                : demoMode ? Totp.demoSecret(totp.persona()) : null;
        if (secret == null) {
            throw new DomainException("totp_not_enrolled", "Enrol an authenticator app first.", HttpStatus.CONFLICT);
        }
        OptionalLong step = Totp.verify(secret, request.totpCode(), now, totp.lastStep());
        if (step.isEmpty()) {
            tx.executeWithoutResult(status -> audit.record(Actor.human(user.userId()), "auth.step_up_failed",
                    "app_user", user.userId().toString(), "A step-up code was refused", Map.of()));
            throw invalidTotp();
        }
        SessionIssuer.Issued issued = tx.execute(status -> {
            setLastStep(tenantId, user.userId(), step.getAsLong());
            audit.record(Actor.human(user.userId()), "auth.step_up", "app_user", user.userId().toString(),
                    "Confirmed identity with the authenticator (step-up)", Map.of());
            return issuer.issue(tenantId, user.userId(), now);
        });
        cookies.write(http, response, issued.token());
        return CredentialsResponse.stepUp(user.userId(), OffsetDateTime.ofInstant(now.plus(StepUp.WINDOW),
                ZoneOffset.UTC));
    }

    // --- prod login --------------------------------------------------------------------------------------------------

    private record LoginRow(UUID userId, UUID tenantId, String app, String passwordHash, boolean totpEnrolled,
            boolean active, Instant lockedUntil) {
    }

    private CredentialsResponse login(CredentialsRequest request, HttpServletRequest http) {
        String email = request.email() == null ? "" : request.email().strip().toLowerCase(Locale.ROOT);
        rateLimit("login:" + email + "|" + http.getRemoteAddr(), 5, Duration.ofMinutes(1));
        Optional<LoginRow> found = tx.execute(status -> jdbc.sql("select * from platform_find_login(:email)")
                .param("email", email)
                .query((rs, n) -> {
                    Timestamp locked = rs.getTimestamp("locked_until");
                    return new LoginRow(rs.getObject("user_id", UUID.class), rs.getObject("tenant_id", UUID.class),
                            rs.getString("app"), rs.getString("password_hash"), rs.getBoolean("totp_enrolled"),
                            rs.getBoolean("active"), locked == null ? null : locked.toInstant());
                })
                .optional());
        if (found.isEmpty() || !found.get().active()) {
            PasswordHasher.verify(request.password(), "$pbkdf2-sha256$i=1000$AAAAAAAAAAAAAAAAAAAAAA$AA");
            throw invalidCredentials();
        }
        LoginRow row = found.get();
        if (row.lockedUntil() != null && row.lockedUntil().isAfter(Instant.now())) {
            throw locked(row.lockedUntil());
        }
        if (!PasswordHasher.verify(request.password(), row.passwordHash())) {
            inTenant(row.tenantId(), () -> tx.execute(status -> {
                jdbc.sql("select platform_record_login(:id, false)").param("id", row.userId()).query().listOfRows();
                audit.record(Actor.human(row.userId()), "auth.password_failed", "app_user", row.userId().toString(),
                        "A sign-in with a wrong password was refused", Map.of());
                return null;
            }));
            throw invalidCredentials();
        }
        byte[] newSecret = row.totpEnrolled() ? null : Totp.newSecret();
        String id = newChallenge(new Challenge(Kind.LOGIN, row.tenantId(), row.userId(), newSecret, null,
                Instant.now().plus(CHALLENGE_TTL)));
        return new CredentialsResponse("LOGIN", null, null,
                newSecret == null ? null : Totp.otpauthUri("Mizan", email, newSecret), id, newSecret != null,
                newSecret == null ? null : Totp.base32(newSecret), null, null);
    }

    private CredentialsResponse enrol(CredentialsRequest request) {
        if (request.inviteToken() == null || request.inviteToken().isBlank()) {
            throw invalidCredentials();
        }
        byte[] hash = sha256(request.inviteToken().strip());
        record Invitation(UUID userId, UUID tenantId, String email, Instant expiresAt) {
        }
        Optional<Invitation> found = tx.execute(status -> jdbc.sql("select * from platform_find_invitation(:hash)")
                .param("hash", hash)
                .query((rs, n) -> new Invitation(rs.getObject("user_id", UUID.class),
                        rs.getObject("tenant_id", UUID.class), rs.getString("email"),
                        rs.getTimestamp("invite_expires_at").toInstant()))
                .optional());
        if (found.isEmpty()) {
            throw invalidCredentials();
        }
        if (found.get().expiresAt().isBefore(Instant.now())) {
            throw new DomainException("invitation_expired", "This invitation has expired; ask for a new one.",
                    HttpStatus.GONE);
        }
        if (!PasswordHasher.acceptable(request.password())) {
            throw new DomainException("weak_password", "Use 12 to 128 characters and avoid common passwords.",
                    HttpStatus.UNPROCESSABLE_CONTENT);
        }
        byte[] secret = Totp.newSecret();
        String id = newChallenge(new Challenge(Kind.ENROL, found.get().tenantId(), found.get().userId(), secret,
                PasswordHasher.hash(request.password()), Instant.now().plus(CHALLENGE_TTL)));
        return new CredentialsResponse("ENROL", null, null, Totp.otpauthUri("Mizan", found.get().email(), secret), id,
                true, Totp.base32(secret), null, null);
    }

    private CredentialsResponse complete(CredentialsRequest request, HttpServletRequest http,
            HttpServletResponse response) {
        Challenge challenge = challenges.remove(request.challengeId());
        if (challenge == null || challenge.expiresAt().isBefore(Instant.now())) {
            throw new DomainException("challenge_expired", "Start the sign-in again.", HttpStatus.UNAUTHORIZED);
        }
        Instant now = Instant.now();
        SessionIssuer.Issued issued = inTenant(challenge.tenantId(), () -> tx.execute(status -> {
            UserTotp totp = userTotp(challenge.tenantId(), challenge.userId());
            byte[] secret = challenge.newSecret() != null ? challenge.newSecret()
                    : cipher.decrypt(TOTP_FIELD, totp.ciphertext());
            OptionalLong step = Totp.verify(secret, request.totpCode(), now, totp.lastStep());
            if (step.isEmpty()) {
                throw invalidTotp();
            }
            if (challenge.newSecret() != null) {
                jdbc.sql("""
                                update app_user set totp_secret_ciphertext = :ct, totp_key_id = :keyId,
                                       totp_enrolled_at = :now
                                where tenant_id = :tenantId and id = :id
                                """)
                        .param("ct", cipher.encrypt(TOTP_FIELD, secret))
                        .param("keyId", cipher.keyId())
                        .param("now", Timestamp.from(now))
                        .param("tenantId", challenge.tenantId())
                        .param("id", challenge.userId())
                        .update();
            }
            if (challenge.kind() == Kind.ENROL) {
                jdbc.sql("""
                                update app_user set password_hash = :hash, password_set_at = :now,
                                       invite_token_hash = null, invite_expires_at = null
                                where tenant_id = :tenantId and id = :id
                                """)
                        .param("hash", challenge.passwordHash())
                        .param("now", Timestamp.from(now))
                        .param("tenantId", challenge.tenantId())
                        .param("id", challenge.userId())
                        .update();
                audit.record(Actor.human(challenge.userId()), "user.invitation_accepted", "app_user",
                        challenge.userId().toString(), "Accepted the invitation and set a password", Map.of());
            }
            if (challenge.newSecret() != null) {
                audit.record(Actor.human(challenge.userId()), "user.totp_enrolled", "app_user",
                        challenge.userId().toString(), "Enrolled an authenticator app", Map.of());
            }
            setLastStep(challenge.tenantId(), challenge.userId(), step.getAsLong());
            jdbc.sql("select platform_record_login(:id, true)").param("id", challenge.userId()).query().listOfRows();
            audit.record(Actor.human(challenge.userId()), "auth.login", "app_user", challenge.userId().toString(),
                    "Signed in with password and authenticator", Map.of());
            return issuer.issue(challenge.tenantId(), challenge.userId(), null);
        }));
        cookies.write(http, response, issued.token());
        Instant expires = issued.token().getExpiresAt();
        return new CredentialsResponse(challenge.kind().name(), challenge.userId(), null, null, null, null, null,
                issued.me().user().app(), expires == null ? null : OffsetDateTime.ofInstant(expires, ZoneOffset.UTC));
    }

    // --- helpers -----------------------------------------------------------------------------------------------------

    private UserTotp userTotp(UUID tenantId, UUID userId) {
        return jdbc.sql("""
                        select persona_key, email, totp_secret_ciphertext, totp_last_step
                        from app_user where tenant_id = :tenantId and id = :id
                        """)
                .param("tenantId", tenantId)
                .param("id", userId)
                .query((rs, n) -> {
                    long last = rs.getLong("totp_last_step");
                    return new UserTotp(rs.getString("persona_key"), rs.getString("email"),
                            rs.getBytes("totp_secret_ciphertext"), rs.wasNull() ? null : last);
                })
                .optional()
                .orElseThrow(() -> new DomainException("session_expired", "Sign in again.", HttpStatus.UNAUTHORIZED));
    }

    private void setLastStep(UUID tenantId, UUID userId, long step) {
        jdbc.sql("update app_user set totp_last_step = :step where tenant_id = :tenantId and id = :id")
                .param("step", step)
                .param("tenantId", tenantId)
                .param("id", userId)
                .update();
    }

    private String newChallenge(Challenge challenge) {
        Instant now = Instant.now();
        challenges.values().removeIf(c -> c.expiresAt().isBefore(now));
        String id = UUID.randomUUID().toString();
        challenges.put(id, challenge);
        return id;
    }

    void rateLimit(String key, int max, Duration window) {
        Instant now = Instant.now();
        Deque<Instant> bucket = buckets.computeIfAbsent(key, k -> new ArrayDeque<>());
        synchronized (bucket) {
            while (!bucket.isEmpty() && bucket.peekFirst().isBefore(now.minus(window))) {
                bucket.pollFirst();
            }
            if (bucket.size() >= max) {
                throw new DomainException("rate_limited", "Too many attempts; wait a moment.",
                        HttpStatus.TOO_MANY_REQUESTS, Map.of("retryAfterSeconds", window.toSeconds()));
            }
            bucket.addLast(now);
        }
    }

    static byte[] sha256(String token) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static <T> T inTenant(UUID tenantId, Callable<T> work) {
        try {
            return TenantContext.callAs(tenantId, work);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static DomainException invalidCredentials() {
        return new DomainException("invalid_credentials", "The email or password is not right.",
                HttpStatus.UNAUTHORIZED);
    }

    private static DomainException invalidTotp() {
        return new DomainException("invalid_totp", "That code is not right or was already used.",
                HttpStatus.UNAUTHORIZED);
    }

    private static DomainException locked(Instant until) {
        return new DomainException("account_locked", "Too many failed sign-ins; try again later.", HttpStatus.LOCKED,
                Map.of("lockedUntil", until.toString()));
    }
}
