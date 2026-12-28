package app.mizan.platform;

import app.mizan.platform.ai.AiStatus;
import app.mizan.platform.ai.AiStatusService;
import app.mizan.platform.security.AuthMode;
import app.mizan.platform.security.AuthProperties;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Instant;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** Public facts about the running instance ({@code /api/meta/**} needs no session). */
@RestController
@RequestMapping("/api/meta")
class MetaController {

    /**
     * The body of {@code GET /api/meta/auth}: exactly {@code {"mode":"demo"}} or {@code {"mode":"prod"}}.
     *
     * @param mode the authentication mode ({@code app.auth.mode}, ADR-015)
     */
    record AuthStatus(AuthMode mode) {
    }

    private final AuthStatus auth;
    private final AiStatusService ai;

    MetaController(AuthProperties auth, AiStatusService ai) {
        this.auth = new AuthStatus(auth.mode());
        this.ai = ai;
    }

    @GetMapping("/ping")
    Map<String, Object> ping() {
        return Map.of("service", "mizan", "status", "ok", "at", Instant.now().toString());
    }

    @GetMapping("/auth")
    @Operation(summary = "The authentication mode (ADR-015)",
            description = """
                    Public. demo: one-click persona logins, sandboxes and the demo endpoints exist. prod: none of \
                    them is registered (their routes answer 404).""")
    AuthStatus auth() {
        return auth;
    }

    @GetMapping("/ai")
    @Operation(summary = "The AI switch (ADR-014)",
            description = """
                    Public. Exactly {"mode":"off"} while the switch is off (the default); otherwise mode, model, \
                    effortDefaults and fixtureSetVersion. A signed-in back-office user also gets tenantEnabled, \
                    features, budget, usage and mockPrefer.""")
    AiStatus ai() {
        return ai.status();
    }

    /** Proves that SSE is not buffered anywhere between Spring and the browser (nginx, Vite proxy). */
    @GetMapping(path = "/sse-check", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    SseEmitter sseCheck(HttpServletResponse response) {
        response.setHeader("X-Accel-Buffering", "no");
        response.setHeader("Cache-Control", "no-cache");
        SseEmitter emitter = new SseEmitter(15_000L);
        Thread.ofVirtual().start(() -> {
            try {
                for (int i = 1; i <= 5; i++) {
                    emitter.send(SseEmitter.event().name("tick").data(Map.of("n", i, "at", Instant.now().toString())));
                    Thread.sleep(400);
                }
                emitter.complete();
            } catch (Exception e) {
                emitter.completeWithError(e);
            }
        });
        return emitter;
    }
}
