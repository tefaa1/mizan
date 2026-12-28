package app.mizan.platform.webhooks;

import app.mizan.platform.web.DomainException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.time.InstantSource;
import java.util.Collections;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * The public webhook endpoint (no session, no CSRF; authenticated by the delivery's HMAC signature). Answers fast:
 * the delivery is stored and processed by a job.
 */
@RestController
@Tag(name = "Webhooks", description = "Signed deliveries from connected providers (store, courier feeds)")
public class WebhooksController {

    /** The answer to a delivery. */
    public record DeliveryReceipt(UUID inboxId, String status, UUID originalInboxId) {
    }

    /** Problem codes of deliveries that did not authenticate: each spends the client's failure allowance. */
    static final Set<String> REJECTED = Set.of("not_found", "connector_inactive", "invalid_webhook",
            "invalid_signature", "stale_timestamp", "payload_too_large");

    private final WebhookIntakeService intake;
    private final WebhookRateLimiter rateLimiter;
    private final WebhookRateLimiter clientFailures;

    WebhooksController(WebhookIntakeService intake, WebhookRateLimiter rateLimiter, WebhookProperties properties) {
        this.intake = intake;
        this.rateLimiter = rateLimiter;
        this.clientFailures = new WebhookRateLimiter(properties.clientFailureLimit().capacity(),
                properties.clientFailureLimit().period(), InstantSource.system(),
                "Too many rejected deliveries from this address. Retry later.");
    }

    @PostMapping("/api/webhooks/{connectorId}")
    @Operation(summary = "Receive a signed webhook delivery",
            description = "Headers: X-Mizan-Hmac-Sha256 (base64 HMAC-SHA256, with the connector's secret, of "
                    + "\"<timestamp>\\n<event id>\\n<topic>\\n\" followed by the raw body), "
                    + "X-Mizan-Timestamp (Unix seconds, within 5 minutes of the server's time), "
                    + "X-Mizan-Event-Id (deduplication key) and X-Mizan-Topic. 202 RECEIVED, or 200 DUPLICATE for an "
                    + "event id the connector delivered before. 401 invalid_signature / stale_timestamp, 429 "
                    + "rate_limited.")
    public ResponseEntity<DeliveryReceipt> receive(@PathVariable("connectorId") UUID connectorId,
            @RequestBody(required = false) byte[] body, HttpServletRequest request) {
        // fix SEC-2: the connector's allowance is spent only once the signature verified; rejected deliveries spend the
        // client address's own allowance, and an address that used it up gets 429 before any lookup
        String client = request.getRemoteAddr();
        clientFailures.requireAvailable(client);
        WebhookIntakeService.Receipt receipt;
        try {
            receipt = intake.deliver(connectorId, headers(request), body == null ? new byte[0] : body,
                    () -> rateLimiter.acquire(connectorId));
        } catch (DomainException e) {
            if (REJECTED.contains(e.code())) {
                clientFailures.record(client);
            }
            throw e;
        }
        return ResponseEntity.status(receipt.duplicate() ? HttpStatus.OK : HttpStatus.ACCEPTED)
                .body(new DeliveryReceipt(receipt.inboxId(), receipt.status(), receipt.originalInboxId()));
    }

    private static Map<String, String> headers(HttpServletRequest request) {
        Map<String, String> headers = new HashMap<>();
        for (String name : Collections.list(request.getHeaderNames())) {
            headers.put(name.toLowerCase(Locale.ROOT), request.getHeader(name));
        }
        return headers;
    }
}
