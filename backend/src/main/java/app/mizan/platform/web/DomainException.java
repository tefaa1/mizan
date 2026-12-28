package app.mizan.platform.web;

import java.net.URI;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import org.springframework.http.HttpStatus;

/**
 * A business rule said no. Rendered as {@code application/problem+json} with the given status, the message as
 * {@code detail}, a stable, machine-readable {@code code} (snake_case, e.g. {@code credit_limit_exceeded}) that clients
 * branch on, and a problem {@code type} ({@code about:blank} unless given, e.g. {@code /problems/period-closed} to
 * match the database problems of {@link SqlStateProblems}). Optional extra properties become additional problem
 * members.
 */
public class DomainException extends RuntimeException {

    private final URI type;
    private final String code;
    private final HttpStatus status;
    private final Map<String, Object> properties;

    public DomainException(String code, String message, HttpStatus status) {
        this(Problems.BLANK_TYPE, code, message, status, Map.of());
    }

    public DomainException(String code, String message, HttpStatus status, Map<String, ?> properties) {
        this(Problems.BLANK_TYPE, code, message, status, properties);
    }

    public DomainException(URI type, String code, String message, HttpStatus status, Map<String, ?> properties) {
        super(message);
        this.type = Objects.requireNonNullElse(type, Problems.BLANK_TYPE);
        this.code = Objects.requireNonNull(code, "code");
        this.status = Objects.requireNonNull(status, "status");
        this.properties = Collections.unmodifiableMap(new LinkedHashMap<>(Objects.requireNonNull(properties, "properties")));
    }

    public static DomainException notFound(String entityType, Object id) {
        return new DomainException("not_found", entityType + " " + id + " was not found", HttpStatus.NOT_FOUND);
    }

    public static DomainException conflict(String code, String message) {
        return new DomainException(code, message, HttpStatus.CONFLICT);
    }

    public static DomainException badRequest(String code, String message) {
        return new DomainException(code, message, HttpStatus.BAD_REQUEST);
    }

    public static DomainException forbidden(String code, String message) {
        return new DomainException(code, message, HttpStatus.FORBIDDEN);
    }

    /** The problem type URI ({@code about:blank} by default). */
    public URI type() {
        return type;
    }

    public String code() {
        return code;
    }

    public HttpStatus status() {
        return status;
    }

    public Map<String, Object> properties() {
        return properties;
    }
}
