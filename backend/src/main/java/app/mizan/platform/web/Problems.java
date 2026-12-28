package app.mizan.platform.web;

import java.net.URI;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;

/**
 * Builds the RFC 9457 problem documents the API returns for every error. Every problem carries a stable
 * {@code code}; validation problems also carry {@code errors: [{field, message}]}.
 */
public final class Problems {

    public static final String CODE = "code";
    public static final String ERRORS = "errors";

    /**
     * Problem member of a 429 or 503 {@link DomainException} saying when to retry; the API also sends it as the
     * {@code Retry-After} header.
     */
    public static final String RETRY_AFTER_SECONDS = "retryAfterSeconds";

    /** 412 {@code stale_version}: the If-Match version is not the record's current one. */
    public static DomainException staleVersion(int currentVersion) {
        return new DomainException(URI.create("/problems/stale-version"), "stale_version",
                "Someone else changed this record in the meantime. Reload it and try again.",
                HttpStatus.PRECONDITION_FAILED, java.util.Map.of("currentVersion", currentVersion));
    }

    /**
     * The version an {@code If-Match} header names: {@code 3}, {@code "3"} or {@code W/"3"}.
     *
     * @throws DomainException 428 {@code if_match_required} without the header, 400 {@code invalid_if_match} when it
     *                         is no version
     */
    public static int ifMatchVersion(String ifMatch) {
        if (ifMatch == null || ifMatch.isBlank()) {
            throw new DomainException("if_match_required",
                    "Send the version you are changing in the If-Match header (the ETag of the record).",
                    HttpStatus.PRECONDITION_REQUIRED);
        }
        String value = ifMatch.strip();
        if (value.startsWith("W/")) {
            value = value.substring(2);
        }
        if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
            value = value.substring(1, value.length() - 1);
        }
        try {
            return Integer.parseInt(value.strip());
        } catch (NumberFormatException e) {
            throw DomainException.badRequest("invalid_if_match", "If-Match must name a record version, e.g. \"3\".");
        }
    }

    /** The ETag of a record version: {@code "3"}. */
    public static String etag(int version) {
        return "\"" + version + "\"";
    }

    /** RFC 9457: the problem has no more semantics than its status code; {@code code} refines it. */
    public static final URI BLANK_TYPE = URI.create("about:blank");

    /** One rejected input value. {@code field} is a request parameter name or a JSON property path. */
    public record InvalidField(String field, String message) {
    }

    private Problems() {
    }

    public static ProblemDetail of(HttpStatusCode status, String code, String detail) {
        return of(BLANK_TYPE, status, code, detail);
    }

    /** A problem with an explicit type URI, e.g. {@code /problems/period-closed}. */
    public static ProblemDetail of(URI type, HttpStatusCode status, String code, String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        HttpStatus known = HttpStatus.resolve(status.value());
        if (known != null) {
            problem.setTitle(known.getReasonPhrase());
        }
        problem.setType(type == null ? BLANK_TYPE : type);
        problem.setProperty(CODE, code);
        return problem;
    }

    /**
     * 501 {@code not_implemented}: the answer of an endpoint that exists in the contract (OpenAPI, routes) but whose
     * behaviour a later phase delivers. Throw it from the stub: {@code throw Problems.notImplemented();}.
     */
    public static DomainException notImplemented() {
        return notImplemented("This feature is not implemented yet.");
    }

    /** {@link #notImplemented()} with a specific detail. */
    public static DomainException notImplemented(String detail) {
        return new DomainException("not_implemented", detail, HttpStatus.NOT_IMPLEMENTED);
    }

    /**
     * Fills in what every problem of the API carries but a framework-built one may lack: {@code type}
     * ({@code about:blank}), {@code instance} (the request path) and a {@code code} derived from the status.
     */
    public static ProblemDetail complete(ProblemDetail problem, HttpStatusCode status, String requestPath) {
        if (problem.getType() == null) {
            problem.setType(BLANK_TYPE);
        }
        if (problem.getInstance() == null && requestPath != null) {
            try {
                problem.setInstance(URI.create(requestPath));
            } catch (IllegalArgumentException ignored) {
                // Not a valid URI reference: leave instance unset rather than echo a malformed path.
            }
        }
        if (problem.getProperties() == null || !problem.getProperties().containsKey(CODE)) {
            problem.setProperty(CODE, defaultCode(status));
        }
        return problem;
    }

    public static ProblemDetail validation(List<InvalidField> errors) {
        ProblemDetail problem = of(HttpStatus.BAD_REQUEST, "validation_failed", "The request has invalid fields.");
        problem.setProperty(ERRORS, List.copyOf(errors));
        return problem;
    }

    /** The generic code for a status, used when no more specific code applies. */
    public static String defaultCode(HttpStatusCode status) {
        return switch (status.value()) {
            case 400 -> "bad_request";
            case 401 -> "unauthorized";
            case 403 -> "forbidden";
            case 404 -> "not_found";
            case 405 -> "method_not_allowed";
            case 406 -> "not_acceptable";
            case 409 -> "conflict";
            case 413 -> "payload_too_large";
            case 415 -> "unsupported_media_type";
            case 412 -> "precondition_failed";
            case 422 -> "unprocessable_content";
            case 429 -> "too_many_requests";
            case 501 -> "not_implemented";
            case 503 -> "service_unavailable";
            default -> status.is5xxServerError() ? "internal_error" : "error";
        };
    }

    /** A safe, generic sentence for a status; never derived from exception messages. */
    public static String defaultDetail(HttpStatusCode status) {
        return switch (status.value()) {
            case 400 -> "The request could not be processed.";
            case 401 -> "Sign in to continue.";
            case 403 -> "You do not have permission to do this.";
            case 404 -> "The requested resource was not found.";
            case 405 -> "This method is not supported for the resource.";
            case 409 -> "The request conflicts with the current state of the resource.";
            case 429 -> "Too many requests. Try again later.";
            default -> status.is5xxServerError()
                    ? "An unexpected error occurred. It has been logged."
                    : "The request could not be processed.";
        };
    }
}
