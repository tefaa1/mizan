package app.mizan.platform.demo;

import app.mizan.platform.security.ConditionalOnPersonaLogin;
import app.mizan.platform.security.PersonaLogin;
import app.mizan.platform.security.SessionCookies;
import app.mizan.platform.security.SessionTokens;
import app.mizan.platform.security.SessionUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import java.util.List;
import java.util.Optional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * One-click persona logins. Registered only while persona logins are on ({@link ConditionalOnPersonaLogin}: demo mode);
 * in {@code app.auth.mode=prod} both routes answer 404 like any unknown route, and a prod startup fails if this
 * {@link PersonaLogin} bean is ever defined (ADR-015).
 */
@RestController
@RequestMapping("/api/auth")
@Tag(name = "Auth", description = "One-click demo personas and the cookie session")
@ConditionalOnPersonaLogin
class PersonaLoginController implements PersonaLogin {

    private final DemoSessions sessions;
    private final SessionTokens tokens;
    private final SessionCookies cookies;

    PersonaLoginController(DemoSessions sessions, SessionTokens tokens, SessionCookies cookies) {
        this.sessions = sessions;
        this.tokens = tokens;
        this.cookies = cookies;
    }

    @GetMapping("/personas")
    @Operation(summary = "Personas of the fictional demo company", description = "Public. Web personas first.")
    public List<PersonaView> personas() {
        return sessions.personas();
    }

    @PostMapping("/demo-login")
    @Operation(summary = "Sign in as a persona",
            description = """
                    Public, but CSRF-protected like every POST. Without a session it clones a fresh sandbox from the \
                    seed company (limited per client IP; 429 when exceeded). With a valid sandbox session it switches \
                    persona inside that sandbox, so the visitor keeps their data. Sets the HttpOnly session cookie.""")
    public MeResponse demoLogin(@Valid @RequestBody DemoLoginRequest body, HttpServletRequest request,
            HttpServletResponse response) {
        // The session cookie is not read by the security filters on public endpoints; read it here, leniently.
        Optional<SessionUser> current = SessionCookies.read(request).flatMap(tokens::read);
        DemoSessions.Login login = sessions.login(body.persona(), current,
                ClientAddresses.rateLimitKey(request.getRemoteAddr()), body.scenario());
        cookies.write(request, response, login.token());
        return login.me();
    }
}
