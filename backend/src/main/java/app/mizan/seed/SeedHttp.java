package app.mizan.seed;

import app.mizan.platform.demo.SessionIssuer;
import app.mizan.platform.security.SessionCookies;
import app.mizan.platform.tenancy.EntityScope;
import app.mizan.platform.time.SeedDateFilter;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The R2 seed steps' way into the application (integrator decision D-S1): real HTTP requests to the app's own port, as
 * the named personas of the SEED tenant being built, so every R2 history item goes through the same controllers,
 * permission checks, segregation-of-duties rules, idempotency and step-up as the tours. A dated request carries
 * {@link SeedDateFilter#HEADER} so it runs with that business date (the seed clock of r2a 9.4).
 */
@Component
public class SeedHttp {

    private final Environment env;
    private final SessionIssuer issuer;
    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final JsonMapper json;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    SeedHttp(Environment env, SessionIssuer issuer, JdbcClient jdbc, PlatformTransactionManager tm, JsonMapper json) {
        this.env = env;
        this.issuer = issuer;
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(tm);
        this.json = json;
    }

    /** A request's answer. */
    public record Answer(int status, JsonNode body, Map<String, List<String>> headers) {
        public String etag() {
            List<String> values = headers.getOrDefault("etag", List.of());
            return values.isEmpty() ? null : values.getFirst();
        }
    }

    /** One file part of a multipart request. */
    public record Part(String name, String fileName, String contentType, byte[] bytes) {
    }

    /** A persona of one SEED tenant, optionally on a business date and stepped up. */
    public final class As {
        private final UUID tenantId;
        private final String persona;
        private LocalDate date;
        private boolean stepUp;
        private UUID entityId;

        As(UUID tenantId, String persona) {
            this.tenantId = tenantId;
            this.persona = persona;
        }

        public As on(LocalDate businessDate) {
            this.date = businessDate;
            return this;
        }

        public As steppedUp() {
            this.stepUp = true;
            return this;
        }

        public As entity(UUID entity) {
            this.entityId = entity;
            return this;
        }

        private final Map<String, String> extra = new LinkedHashMap<>();

        public As header(String name, String value) {
            extra.put(name, value);
            return this;
        }

        public JsonNode get(String path) {
            return ok("GET", path, send("GET", path, null, null, null, null));
        }

        public JsonNode get(String path, Map<String, ?> query) {
            return get(path + query(query));
        }

        public JsonNode post(String path, Object body) {
            return ok("POST", path, send("POST", path, body, null, UUID.randomUUID().toString(), null));
        }

        public JsonNode post(String path, Object body, String ifMatch) {
            return ok("POST", path, send("POST", path, body, ifMatch, UUID.randomUUID().toString(), null));
        }

        public JsonNode put(String path, Object body, String ifMatch) {
            return ok("PUT", path, send("PUT", path, body, ifMatch, UUID.randomUUID().toString(), null));
        }

        public JsonNode multipart(String path, Object command, String commandPart, List<Part> files) {
            return ok("POST", path, send("POST", path, command, null, UUID.randomUUID().toString(),
                    new Multipart(commandPart, files)));
        }

        /** A multipart PUT (command part plus files) with If-Match. */
        public JsonNode multipartPut(String path, Object command, String commandPart, List<Part> files, String ifMatch) {
            return ok("PUT", path, send("PUT", path, command, ifMatch, UUID.randomUUID().toString(),
                    new Multipart(commandPart, files)));
        }

        public Answer raw(String method, String path, Object body, String ifMatch) {
            return send(method, path, body, ifMatch, UUID.randomUUID().toString(), null);
        }

        private Answer send(String method, String path, Object body, String ifMatch, String idempotencyKey,
                Multipart multipart) {
            UUID userId = userId(tenantId, persona);
            SessionIssuer.Issued issued = inTenant(tenantId,
                    () -> issuer.issue(tenantId, userId, stepUp ? Instant.now() : null));
            String xsrf = UUID.randomUUID().toString();
            HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(base() + path))
                    .timeout(Duration.ofMinutes(2))
                    .header("Cookie", SessionCookies.NAME + "=" + issued.token().getTokenValue() + "; XSRF-TOKEN="
                            + xsrf)
                    .header("X-XSRF-TOKEN", xsrf)
                    .header("Accept", "application/json");
            if (date != null) {
                request.header(SeedDateFilter.HEADER, date + " " + SeedDateFilter.token());
            }
            if (entityId != null) {
                request.header("X-Mizan-Entity", entityId.toString());
            }
            extra.forEach(request::header);
            if (ifMatch != null) {
                request.header("If-Match", ifMatch.startsWith("\"") || ifMatch.startsWith("W/") ? ifMatch
                        : "\"" + ifMatch + "\"");
            }
            if (!"GET".equals(method)) {
                request.header("Idempotency-Key", idempotencyKey);
            }
            if (multipart != null) {
                String boundary = "seed" + UUID.randomUUID().toString().replace("-", "");
                request.header("Content-Type", "multipart/form-data; boundary=" + boundary);
                request.method(method, HttpRequest.BodyPublishers.ofByteArray(multipart.render(boundary, body)));
            } else if (body != null) {
                request.header("Content-Type", "application/json");
                request.method(method, HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(body)));
            } else {
                request.method(method, HttpRequest.BodyPublishers.noBody());
            }
            try {
                HttpResponse<byte[]> response = client.send(request.build(), HttpResponse.BodyHandlers.ofByteArray());
                byte[] bytes = response.body();
                JsonNode parsed = null;
                if (bytes != null && bytes.length > 0) {
                    try {
                        parsed = json.readTree(bytes);
                    } catch (RuntimeException e) {
                        parsed = json.getNodeFactory().stringNode(new String(bytes, StandardCharsets.UTF_8));
                    }
                }
                return new Answer(response.statusCode(), parsed, response.headers().map());
            } catch (IOException e) {
                throw new IllegalStateException(method + " " + path + " failed: " + e.getMessage(), e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(method + " " + path + " was interrupted", e);
            }
        }

        private JsonNode ok(String method, String path, Answer answer) {
            if (answer.status() >= 300) {
                throw new IllegalStateException("Seed request " + method + " " + path + " as " + persona + " answered "
                        + answer.status() + ": " + answer.body());
            }
            JsonNode body = answer.body() == null ? json.createObjectNode() : answer.body();
            if (body instanceof ObjectNode object && answer.etag() != null && !object.has("_etag")) {
                object.put("_etag", answer.etag());
            }
            return body;
        }
    }

    private record Multipart(String commandPart, List<Part> files) {
        byte[] render(String boundary, Object command) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            if (command != null) {
                write(out, "--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + commandPart
                        + "\"\r\nContent-Type: application/json\r\n\r\n");
                out.writeBytes(JsonMapper.builder().build().writeValueAsBytes(command));
                write(out, "\r\n");
            }
            for (Part part : files) {
                write(out, "--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + part.name()
                        + "\"; filename=\"" + part.fileName() + "\"\r\nContent-Type: " + part.contentType()
                        + "\r\n\r\n");
                out.writeBytes(part.bytes());
                write(out, "\r\n");
            }
            write(out, "--" + boundary + "--\r\n");
            return out.toByteArray();
        }

        private static void write(ByteArrayOutputStream out, String text) {
            out.writeBytes(text.getBytes(StandardCharsets.UTF_8));
        }
    }

    /** Acts as {@code persona} in the SEED tenant {@code tenantId}. */
    public As as(UUID tenantId, String persona) {
        return new As(tenantId, persona);
    }

    public ObjectNode object() {
        return json.createObjectNode();
    }

    public JsonMapper json() {
        return json;
    }

    private final Map<String, UUID> users = new LinkedHashMap<>();

    private synchronized UUID userId(UUID tenantId, String persona) {
        return users.computeIfAbsent(tenantId + ":" + persona, key -> inTenant(tenantId, () -> jdbc.sql(
                        "select id from app_user where tenant_id = :t and persona_key = :p")
                .param("t", tenantId).param("p", persona).query(UUID.class).optional()
                .orElseThrow(() -> new IllegalStateException("The seed tenant has no persona " + persona))));
    }

    private <T> T inTenant(UUID tenantId, java.util.concurrent.Callable<T> work) {
        try {
            return EntityScope.callWithAll(tenantId, () -> tx.execute(status -> {
                try {
                    return work.call();
                } catch (RuntimeException e) {
                    throw e;
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            }));
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private String base() {
        String port = env.getProperty("local.server.port");
        if (port == null) {
            throw new IllegalStateException("The seed's R2 steps need the web server (local.server.port is not set)");
        }
        return "http://127.0.0.1:" + port;
    }

    static String query(Map<String, ?> query) {
        if (query == null || query.isEmpty()) {
            return "";
        }
        List<String> parts = new ArrayList<>();
        query.forEach((k, v) -> parts.add(URLEncoder.encode(k, StandardCharsets.UTF_8) + "="
                + URLEncoder.encode(String.valueOf(v), StandardCharsets.UTF_8)));
        return "?" + String.join("&", parts);
    }
}
