package app.mizan.platform.events;

import app.mizan.platform.security.SessionUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.Set;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@Tag(name = "Events", description = "Server-Sent Events of the current workspace")
public class EventsController {

    private final EventHub hub;

    public EventsController(EventHub hub) {
        this.hub = hub;
    }

    /**
     * Streams events of the caller's tenant for the requested topics: first a snapshot per topic that has a provider,
     * then {@code ready}, then live events; a comment line every 15 s keeps proxies from closing the connection. Only
     * declared topics the caller's permissions allow; the stream ends when the session does.
     */
    @GetMapping("/api/events")
    @Operation(summary = "Subscribe to live events (text/event-stream), e.g. ?topics=clock",
            description = """
                    400 unknown_topic for a topic nobody declared, 403 topic_forbidden for one the session's \
                    permissions do not allow. The stream ends when the session expires, signs out or switches \
                    persona; the browser then reconnects with its current session.""")
    public ResponseEntity<SseEmitter> events(@RequestParam("topics") String topics) {
        SessionUser session = SessionUser.require();
        Subscriber subscriber = new Subscriber(session.tenantId(), session.userId(), Set.copyOf(session.permissions()),
                SessionUser.currentExpiry().orElse(null));
        SseEmitter emitter = hub.subscribe(subscriber, EventHub.parseTopics(topics));
        return ResponseEntity.ok()
                .header("X-Accel-Buffering", "no")
                .header(HttpHeaders.CACHE_CONTROL, "no-cache, no-transform")
                .contentType(MediaType.TEXT_EVENT_STREAM)
                .body(emitter);
    }
}
