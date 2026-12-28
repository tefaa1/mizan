package app.mizan.platform.web;

import app.mizan.platform.security.CurrentUser;
import app.mizan.platform.tenancy.TenantContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.InstantSource;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.multipart.MultipartHttpServletRequest;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.util.ContentCachingResponseWrapper;
import org.springframework.web.util.WebUtils;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Enforces {@link Idempotent} (SPEC 2.4). Before the handler runs, the key is reserved in {@code idempotency_key} with
 * a fingerprint of the request (SHA-256 of method, path, query and body; of a multipart request every part's name,
 * file name, type and bytes, and every field). The first request with a key runs and its response (status, content
 * type, Location, body) is stored after it completes; the same key with the same request replays that response (header
 * {@code Idempotent-Replayed: true}); the same key with a different request answers 422
 * {@code idempotency_key_reused}. A duplicate arriving while the first request still runs waits up to
 * {@code app.idempotency.wait-for-concurrent}, then answers 409 {@code idempotency_request_in_progress}. Failures
 * (5xx, unhandled exceptions) are not stored: the key can be retried. Keys are per tenant, user and scope.
 */
class IdempotencyInterceptor implements HandlerInterceptor {

    static final String REPLAYED_HEADER = "Idempotent-Replayed";

    private static final Logger log = LoggerFactory.getLogger(IdempotencyInterceptor.class);
    private static final String STATE = IdempotencyInterceptor.class.getName() + ".state";
    private static final int MAX_KEY_LENGTH = 255;
    private static final long POLL_MILLIS = 50;

    /** The reservation a request holds. */
    private record Reservation(UUID tenantId, String scope, String key, String fingerprint) {
    }

    private final IdempotencyStore store;
    private final CurrentUser currentUser;
    private final JsonMapper json;
    private final IdempotencyProperties properties;
    private final InstantSource clock;

    IdempotencyInterceptor(IdempotencyStore store, CurrentUser currentUser, JsonMapper json,
            IdempotencyProperties properties, InstantSource clock) {
        this.store = store;
        this.currentUser = currentUser;
        this.json = json;
        this.properties = properties;
        this.clock = clock;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws IOException {
        if (!(handler instanceof HandlerMethod method)) {
            return true;
        }
        Idempotent idempotent = method.getMethodAnnotation(Idempotent.class);
        if (idempotent == null) {
            return true;
        }
        String key = request.getHeader(IdempotencyFilter.HEADER);
        if (key == null || key.isBlank()) {
            throw DomainException.badRequest("idempotency_key_required",
                    "Send an Idempotency-Key header (a fresh UUID per action) with this request.");
        }
        key = key.strip();
        if (key.length() > MAX_KEY_LENGTH) {
            throw DomainException.badRequest("invalid_idempotency_key",
                    "The Idempotency-Key header is longer than " + MAX_KEY_LENGTH + " characters.");
        }
        UUID tenantId = TenantContext.require();
        Reservation reservation = new Reservation(tenantId, scope(idempotent, request), key, fingerprint(request));
        Instant deadline = clock.instant().plus(properties.waitForConcurrent());
        while (true) {
            if (store.reserve(tenantId, reservation.scope(), key, reservation.fingerprint(),
                    currentUser.isAuthenticated() ? currentUser.userId() : null)) {
                request.setAttribute(STATE, reservation);
                return true;
            }
            Optional<IdempotencyStore.Entry> existing = store.find(tenantId, reservation.scope(), key);
            if (existing.isEmpty()) {
                continue; // released meanwhile: reserve again
            }
            IdempotencyStore.Entry entry = existing.get();
            if (!entry.fingerprint().equals(reservation.fingerprint())) {
                throw new DomainException("idempotency_key_reused", "This Idempotency-Key was already used for a "
                        + "different request. Use a new key for a new action.", HttpStatus.UNPROCESSABLE_CONTENT);
            }
            if (entry.status() != null) {
                replay(response, entry);
                return false;
            }
            Instant now = clock.instant();
            if (entry.createdAt().isBefore(now.minus(properties.abandonedAfter()))) {
                log.warn("Taking over idempotency key {} of scope {}: reserved at {} without a response",
                        key, reservation.scope(), entry.createdAt());
                store.release(tenantId, reservation.scope(), key, entry.fingerprint());
                continue;
            }
            if (!now.isBefore(deadline)) {
                throw new DomainException("idempotency_request_in_progress", "The same request is still being "
                        + "processed. Try again in a moment.", HttpStatus.CONFLICT,
                        Map.of(Problems.RETRY_AFTER_SECONDS, 1));
            }
            sleep();
        }
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler,
            Exception failure) {
        if (!(request.getAttribute(STATE) instanceof Reservation reservation)) {
            return;
        }
        request.removeAttribute(STATE);
        ContentCachingResponseWrapper buffered = WebUtils.getNativeResponse(response,
                ContentCachingResponseWrapper.class);
        int status = response.getStatus();
        try {
            if (failure != null || status >= 500 || buffered == null) {
                store.release(reservation.tenantId(), reservation.scope(), reservation.key(),
                        reservation.fingerprint());
                return;
            }
            store.complete(reservation.tenantId(), reservation.scope(), reservation.key(), reservation.fingerprint(),
                    status, envelope(buffered));
        } catch (RuntimeException e) {
            // the response itself is fine; a retry with the key re-runs the request after the reservation expires
            log.warn("Could not store the response for idempotency key {} of scope {}", reservation.key(),
                    reservation.scope(), e);
        }
    }

    /** {@code <user> <scope>}: the annotation's scope, else the HTTP method and route pattern. */
    private String scope(Idempotent idempotent, HttpServletRequest request) {
        String scope = idempotent.scope();
        if (scope == null || scope.isBlank()) {
            Object pattern = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
            scope = request.getMethod() + " " + (pattern != null ? pattern : request.getRequestURI());
        }
        String user = currentUser.isAuthenticated() ? currentUser.userId().toString() : "anonymous";
        return user + " " + scope;
    }

    private static String fingerprint(HttpServletRequest request) {
        MessageDigest digest = sha256();
        update(digest, request.getMethod() + "\n" + request.getRequestURI()
                + (request.getQueryString() == null ? "" : "?" + request.getQueryString()) + "\n");
        MultipartHttpServletRequest multipart = WebUtils.getNativeRequest(request, MultipartHttpServletRequest.class);
        CachedBodyRequest cached = WebUtils.getNativeRequest(request, CachedBodyRequest.class);
        if (multipart != null) {
            new TreeMap<>(multipart.getParameterMap()).forEach((name, values) ->
                    update(digest, "field:" + name + "=" + String.join("\u0000", values) + "\n"));
            for (Map.Entry<String, List<MultipartFile>> part : new TreeMap<>(multipart.getMultiFileMap()).entrySet()) {
                for (MultipartFile file : part.getValue()) {
                    update(digest, "file:" + part.getKey() + ":" + file.getOriginalFilename() + ":"
                            + file.getContentType() + ":" + file.getSize() + "\n");
                    try {
                        digest.update(file.getBytes());
                    } catch (IOException e) {
                        throw new IllegalStateException("Could not read the uploaded part " + part.getKey(), e);
                    }
                }
            }
        } else if (cached != null) {
            byte[] body = cached.body();
            if (body == null) {
                throw new DomainException("payload_too_large", "The request body is too large for this endpoint.",
                        HttpStatus.CONTENT_TOO_LARGE);
            }
            digest.update(body);
        } else {
            new TreeMap<>(request.getParameterMap()).forEach((name, values) ->
                    update(digest, "field:" + name + "=" + String.join("\u0000", values) + "\n"));
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    /**
     * The stored response: {@code {contentType, location, text | base64}}. The body is kept as a string (JSON and
     * text bodies as UTF-8 text, anything else as base64), never as a JSON value: {@code jsonb} would reorder its keys
     * and the replay must be the original bytes.
     */
    private String envelope(ContentCachingResponseWrapper response) {
        ObjectNode envelope = json.createObjectNode();
        String contentType = response.getContentType();
        if (contentType != null) {
            envelope.put("contentType", contentType);
        }
        String location = response.getHeader(HttpHeaders.LOCATION);
        if (location != null) {
            envelope.put("location", location);
        }
        byte[] body = response.getContentAsByteArray();
        if (body.length > 0) {
            if (isUtf8Text(contentType)) {
                envelope.put("text", new String(body, StandardCharsets.UTF_8));
            } else {
                envelope.put("base64", Base64.getEncoder().encodeToString(body));
            }
        }
        return json.writeValueAsString(envelope);
    }

    private void replay(HttpServletResponse response, IdempotencyStore.Entry entry) throws IOException {
        JsonNode envelope = entry.response() == null ? json.createObjectNode() : json.readTree(entry.response());
        response.setStatus(entry.status());
        response.setHeader(REPLAYED_HEADER, "true");
        JsonNode contentType = envelope.get("contentType");
        if (contentType != null && !contentType.isNull()) {
            response.setContentType(contentType.asString());
        }
        JsonNode location = envelope.get("location");
        if (location != null && !location.isNull()) {
            response.setHeader(HttpHeaders.LOCATION, location.asString());
        }
        byte[] body = null;
        if (envelope.hasNonNull("text")) {
            body = envelope.get("text").asString().getBytes(StandardCharsets.UTF_8);
        } else if (envelope.hasNonNull("base64")) {
            body = Base64.getDecoder().decode(envelope.get("base64").asString());
        }
        if (body != null) {
            response.setContentLength(body.length);
            response.getOutputStream().write(body);
        }
    }

    /** JSON (UTF-8 by definition, RFC 8259) and text declared as UTF-8 survive a round trip through a string. */
    private static boolean isUtf8Text(String contentType) {
        if (contentType == null) {
            return false;
        }
        try {
            MediaType type = MediaType.parseMediaType(contentType);
            if (type.getSubtype().equals("json") || type.getSubtype().endsWith("+json")) {
                return true;
            }
            return type.getType().equals("text") && type.getCharset() != null
                    && type.getCharset().equals(StandardCharsets.UTF_8);
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static void update(MessageDigest digest, String text) {
        digest.update(text.getBytes(StandardCharsets.UTF_8));
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void sleep() {
        try {
            Thread.sleep(POLL_MILLIS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new DomainException("idempotency_request_in_progress", "The same request is still being processed.",
                    HttpStatus.CONFLICT, Map.of(Problems.RETRY_AFTER_SECONDS, 1));
        }
    }
}
