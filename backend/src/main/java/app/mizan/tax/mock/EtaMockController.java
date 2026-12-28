package app.mizan.tax.mock;

import app.mizan.tax.internal.EtaApi;
import io.swagger.v3.oas.annotations.Hidden;
import java.time.LocalDate;
import java.util.Map;
import org.springframework.context.annotation.Profile;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The ETA mock over HTTP for demos (profile {@code mocks}; r2a 6.6 "Mock", not counted in the endpoint budget). The
 * sync itself calls {@link MockEtaApi} in process. Every body carries the label "Mock provider"; the mock needs no
 * secret (the token is a fixed placeholder, not a credential).
 */
@RestController
@Profile("mocks")
@Hidden
class EtaMockController {

    private final MockEtaApi api;

    EtaMockController(MockEtaApi api) {
        this.api = api;
    }

    @PostMapping("/mock/eta/connect/token")
    public Map<String, Object> token() {
        return Map.of("access_token", "mock-token-not-a-secret", "token_type", "Bearer", "expires_in", 3600,
                "provider", "Mock provider");
    }

    @GetMapping("/mock/eta/api/v1.0/documents/search")
    public ResponseEntity<Object> search(@RequestParam("taxpayerId") String taxpayerId,
            @RequestParam(name = "direction", defaultValue = "Received") String direction,
            @RequestParam("submissionDateFrom") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam("submissionDateTo") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(name = "pageSize", defaultValue = "20") int pageSize,
            @RequestParam(name = "continuationToken", required = false) String token) {
        try {
            EtaApi.SearchPage page = api.search(taxpayerId, direction, from, to, pageSize, token);
            return ResponseEntity.ok(Map.of("result", page.result(), "metadata",
                    page.continuationToken() == null ? Map.of() : Map.of("continuationToken",
                            page.continuationToken()), "provider", "Mock provider"));
        } catch (EtaApi.EtaException e) {
            return error(e);
        }
    }

    @GetMapping("/mock/eta/api/v1.0/documents/{uuid}/raw")
    public ResponseEntity<Object> raw(@RequestParam("taxpayerId") String taxpayerId,
            @PathVariable("uuid") String uuid) {
        try {
            return ResponseEntity.ok(api.raw(taxpayerId, uuid));
        } catch (EtaApi.EtaException e) {
            return error(e);
        }
    }

    private static ResponseEntity<Object> error(EtaApi.EtaException e) {
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(e.status());
        if (e.status() == 429) {
            builder.header("Retry-After", Long.toString(e.retryAfterSeconds()));
        }
        return builder.body(Map.of("error", e.code(), "provider", "Mock provider"));
    }
}
