package app.mizan.platform;

import app.mizan.platform.approvals.ApprovalDecision;
import app.mizan.platform.approvals.ApprovalRequestView;
import app.mizan.platform.approvals.ApprovalSubjectHandler;
import app.mizan.platform.entity.EntityMode;
import app.mizan.platform.entity.RequiresMode;
import app.mizan.platform.security.Permission;
import app.mizan.platform.web.DomainException;
import app.mizan.platform.web.Idempotent;
import app.mizan.platform.webhooks.ConnectorKind;
import app.mizan.platform.webhooks.WebhookEnvelope;
import app.mizan.platform.webhooks.WebhookProcessor;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Import;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.databind.JsonNode;

/**
 * Test-only beans for the platform service tests ({@link PlatformServicesTest}): an approval subject, endpoints with
 * {@code @Idempotent} and {@code @RequiresMode}, and a webhook processor. Nested in a test configuration, so component
 * scanning never picks them up for other contexts; imported explicitly.
 */
@TestConfiguration(proxyBeanMethods = false)
@Import({PlatformTestBeans.TestApprovalSubject.class, PlatformTestBeans.IdempotencyEndpoints.class,
        PlatformTestBeans.BooksOnlyEndpoints.class, PlatformTestBeans.ModeEndpoints.class,
        PlatformTestBeans.FxRatesProcessor.class})
public class PlatformTestBeans {

    /** Subject type of {@link TestApprovalSubject}; ApprovalsIT inserts its policies. */
    public static final String TEST_SUBJECT = "P2_TEST";

    /** Approval subject "P2_TEST": records its callbacks; a payload with {@code "refuse": true} vetoes decisions. */
    public static class TestApprovalSubject implements ApprovalSubjectHandler {

        public static final ConcurrentLinkedQueue<String> CALLS = new ConcurrentLinkedQueue<>();

        @Override
        public String subjectType() {
            return TEST_SUBJECT;
        }

        @Override
        public Permission defaultPermission() {
            return Permission.WRITEOFFS_APPROVE;
        }

        @Override
        public void beforeDecision(ApprovalRequestView request, UUID deciderId, ApprovalDecision decision) {
            if (request.payload() != null && request.payload().path("refuse").asBoolean(false)) {
                throw DomainException.conflict("test_refused", "The test subject refuses decisions.");
            }
        }

        @Override
        public void onApproved(ApprovalRequestView request, UUID finalApproverId) {
            CALLS.add("APPROVED:" + request.subjectId() + ":" + finalApproverId);
        }

        @Override
        public void onRejected(ApprovalRequestView request, UUID deciderId, String reason) {
            CALLS.add("REJECTED:" + request.subjectId() + ":" + deciderId + ":" + reason);
        }
    }

    /** {@code @Idempotent} endpoints; each counts its executions. */
    @RestController
    @RequestMapping("/api/test/idempotency")
    public static class IdempotencyEndpoints {

        public static final AtomicInteger ECHOES = new AtomicInteger();
        public static final AtomicInteger UPLOADS = new AtomicInteger();
        public static final AtomicInteger SLOW = new AtomicInteger();
        public static final AtomicInteger FAILURES = new AtomicInteger();

        @PostMapping("/echo")
        @Idempotent
        public ResponseEntity<Map<String, Object>> echo(@RequestBody JsonNode body) {
            int n = ECHOES.incrementAndGet();
            return ResponseEntity.created(URI.create("/api/test/idempotency/echo/" + n))
                    .body(Map.of("n", n, "received", body));
        }

        @PostMapping("/upload")
        @Idempotent
        public Map<String, Object> upload(@RequestPart("file") MultipartFile file,
                @RequestParam(name = "note", required = false) String note) {
            return Map.of("n", UPLOADS.incrementAndGet(), "size", file.getSize(),
                    "name", String.valueOf(file.getOriginalFilename()), "note", String.valueOf(note));
        }

        @PostMapping("/slow")
        @Idempotent
        public Map<String, Object> slow(@RequestBody JsonNode body) throws InterruptedException {
            int n = SLOW.incrementAndGet();
            Thread.sleep(body.path("sleepMillis").asLong(800));
            return Map.of("n", n);
        }

        @PostMapping("/boom")
        @Idempotent
        public Map<String, Object> boom(@RequestBody JsonNode body) {
            int n = FAILURES.incrementAndGet();
            if (body.path("fail").asBoolean(true)) {
                throw new IllegalStateException("simulated failure " + n);
            }
            return Map.of("n", n);
        }

        @PostMapping("/rejected")
        @Idempotent
        public Map<String, Object> rejected(@RequestBody JsonNode body) {
            throw DomainException.conflict("test_conflict", "Always 409 (" + body.path("x").asString("") + ")");
        }
    }

    /** A controller of a BOOKS-only module. */
    @RestController
    @RequiresMode(EntityMode.BOOKS)
    public static class BooksOnlyEndpoints {

        @GetMapping("/api/test/books-module/ping")
        public Map<String, String> ping() {
            return Map.of("module", "books");
        }
    }

    /** Method-level module flags next to an unflagged method. */
    @RestController
    public static class ModeEndpoints {

        @GetMapping("/api/test/mode/finance-ops")
        @RequiresMode(EntityMode.FINANCE_OPS)
        public Map<String, String> financeOps() {
            return Map.of("mode", "FINANCE_OPS");
        }

        @GetMapping("/api/test/mode/books")
        @RequiresMode(EntityMode.BOOKS)
        public Map<String, String> books() {
            return Map.of("mode", "BOOKS");
        }

        @GetMapping("/api/test/mode/any")
        public Map<String, String> any() {
            return Map.of("mode", "ANY");
        }
    }

    /** Processes {@code rates/updated} of FX_MOCK connectors; a payload with {@code "fail": true} throws. */
    public static class FxRatesProcessor implements WebhookProcessor {

        public static final ConcurrentLinkedQueue<WebhookEnvelope> PROCESSED = new ConcurrentLinkedQueue<>();

        @Override
        public ConnectorKind connectorKind() {
            return ConnectorKind.FX_MOCK;
        }

        @Override
        public Set<String> topics() {
            return Set.of("rates/updated");
        }

        @Override
        public void process(WebhookEnvelope envelope) {
            if (envelope.payload().path("fail").asBoolean(false)) {
                throw new IllegalStateException("simulated processing failure of " + envelope.providerEventId());
            }
            PROCESSED.add(envelope);
        }

        public static List<String> processedEventIds() {
            return PROCESSED.stream().map(WebhookEnvelope::providerEventId).toList();
        }
    }
}
