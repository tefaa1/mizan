package app.mizan.platform.demo;

import app.mizan.platform.security.ConditionalOnDemoMode;
import app.mizan.platform.security.Permissions;
import app.mizan.platform.security.SessionCookies;
import app.mizan.platform.security.SessionUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Demo mode only (ADR-015): in {@code app.auth.mode=prod} {@code POST /api/demo/reset} answers 404. */
@RestController
@ConditionalOnDemoMode
@RequestMapping("/api/demo")
@Tag(name = "Demo", description = "Demo sandbox controls")
class DemoResetController {

    private final DemoSessions sessions;
    private final SessionCookies cookies;

    DemoResetController(DemoSessions sessions, SessionCookies cookies) {
        this.sessions = sessions;
        this.cookies = cookies;
    }

    @PostMapping("/reset")
    @PreAuthorize("hasAuthority('" + Permissions.DEMO_RESET + "')")
    @Operation(summary = "Reset the demo",
            description = """
                    Clones a fresh sandbox from the seed company for the same persona, deletes the caller's sandbox \
                    and re-issues the session cookie. Counts against the per-client sandbox limit (429 when \
                    exceeded).""")
    public MeResponse reset(@org.springframework.web.bind.annotation.RequestBody(required = false) @jakarta.validation.Valid
            DemoResetRequest body, HttpServletRequest request, HttpServletResponse response) {
        DemoSessions.Login login = sessions.reset(SessionUser.require(),
                ClientAddresses.rateLimitKey(request.getRemoteAddr()), body == null ? null : body.scenario());
        cookies.write(request, response, login.token());
        return login.me();
    }
}
