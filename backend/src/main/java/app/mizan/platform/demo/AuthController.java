package app.mizan.platform.demo;

import app.mizan.platform.security.SessionCookies;
import app.mizan.platform.security.SessionUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * The cookie session, in every auth mode: who is signed in, and signing out. The demo's persona logins live in
 * {@link PersonaLoginController}, which exists only in demo mode (ADR-015).
 */
@RestController
@RequestMapping("/api/auth")
@Tag(name = "Auth", description = "One-click demo personas and the cookie session")
class AuthController {

    private final UserSessions sessions;
    private final SessionCookies cookies;

    AuthController(UserSessions sessions, SessionCookies cookies) {
        this.sessions = sessions;
        this.cookies = cookies;
    }

    @GetMapping("/me")
    @Operation(summary = "The signed-in user, workspace, permissions and switchable personas")
    public MeResponse me() {
        return sessions.me(SessionUser.require());
    }

    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Sign out",
            description = """
                    Revokes the user's sessions (every copy of the cookie stops working), ends their event streams \
                    and clears the cookie. The sandbox stays until it is purged.""")
    public void logout(HttpServletRequest request, HttpServletResponse response) {
        sessions.logout(SessionUser.require());
        cookies.clear(request, response);
    }
}
