package app.mizan.platform.auth;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Local credentials: prod login, enrolment (invitation and TOTP) and step-up (r2a 6.1; r2-integration 7.1 platform #1).
 * LOGIN and ENROL answer 404 in demo mode; STEP_UP needs a session (both apps, both modes).
 */
@RestController
@Tag(name = "Auth", description = "One-click demo personas and the cookie session")
public class CredentialsController {

    private final CredentialsService credentials;

    CredentialsController(CredentialsService credentials) {
        this.credentials = credentials;
    }

    @PostMapping("/api/auth/credentials")
    @PreAuthorize("permitAll()")
    @Operation(summary = "Log in (prod), enrol or step up with credentials",
            description = "LOGIN {email, password} -> challenge, then {challengeId, totpCode} -> session cookie; ENROL "
                    + "{inviteToken, password} -> TOTP enrolment challenge, then {challengeId, totpCode}; STEP_UP "
                    + "{totpCode} -> the cookie is re-issued with a step-up valid 5 minutes. 401 invalid_credentials, "
                    + "423 account_locked, 401 invalid_totp, 410 invitation_expired, 429 rate_limited.")
    public CredentialsResponse credentials(@RequestBody CredentialsRequest request, HttpServletRequest http,
            HttpServletResponse response) {
        return credentials.handle(request, http, response);
    }
}
