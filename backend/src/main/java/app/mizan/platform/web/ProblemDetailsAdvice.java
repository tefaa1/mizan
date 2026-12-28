package app.mizan.platform.web;

import app.mizan.platform.tenancy.TenantNotBoundException;
import app.mizan.platform.web.Problems.InvalidField;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import jakarta.validation.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.TypeMismatchException;
import org.springframework.context.MessageSourceResolvable;
import org.springframework.core.MethodParameter;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AuthenticationTrustResolver;
import org.springframework.security.authentication.AuthenticationTrustResolverImpl;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.validation.FieldError;
import org.springframework.validation.ObjectError;
import org.springframework.validation.method.ParameterErrors;
import org.springframework.validation.method.ParameterValidationResult;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;
import org.springframework.web.util.DisconnectedClientHelper;

/**
 * Turns every exception that leaves a controller into an RFC 9457 {@code application/problem+json} response with a
 * stable {@code code}. Validation failures list the offending fields in {@code errors}. Unexpected errors answer 500
 * with a generic detail and an {@code errorId} that is logged together with the stack trace; exception messages and
 * stack traces never reach the client.
 *
 * <p>Extending {@link ResponseEntityExceptionHandler} also covers Spring MVC's own exceptions (405, 415, 404 for unknown
 * routes, ...) and makes Spring Boot's default problem-details handler back off.
 */
@RestControllerAdvice
public class ProblemDetailsAdvice extends ResponseEntityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ProblemDetailsAdvice.class);
    private static final AuthenticationTrustResolver TRUST_RESOLVER = new AuthenticationTrustResolverImpl();

    /** Members a {@link DomainException} property may not override. */
    private static final Set<String> RESERVED_MEMBERS =
            Set.of("type", "title", "status", "detail", "instance", Problems.CODE, Problems.ERRORS);

    @ExceptionHandler(DomainException.class)
    public ResponseEntity<Object> handleDomain(DomainException ex, WebRequest request) {
        ProblemDetail problem = Problems.of(ex.type(), ex.status(), ex.code(), ex.getMessage());
        ex.properties().forEach((name, value) -> {
            if (!RESERVED_MEMBERS.contains(name)) {
                problem.setProperty(name, value);
            }
        });
        if (ex.status() == HttpStatus.SERVICE_UNAVAILABLE) {
            log.info("Service unavailable: {} ({})", ex.code(), ex.getMessage());
        } else if (ex.status().is5xxServerError() && ex.status() != HttpStatus.NOT_IMPLEMENTED) {
            log.error("Domain error {} ({})", ex.code(), ex.getMessage(), ex);
        } else {
            log.debug("Domain rule rejected the request: {} ({})", ex.code(), ex.getMessage());
        }
        HttpHeaders headers = new HttpHeaders();
        // 429 and 503 problems that know when to come back also say so in the standard header
        if (ex.properties().get(Problems.RETRY_AFTER_SECONDS) instanceof Number seconds) {
            headers.set(HttpHeaders.RETRY_AFTER, Long.toString(Math.max(1, seconds.longValue())));
        }
        return handleExceptionInternal(ex, problem, headers, ex.status(), request);
    }

    @ExceptionHandler({OptimisticLockingFailureException.class, jakarta.persistence.OptimisticLockException.class})
    public ResponseEntity<Object> handleOptimisticLock(Exception ex, WebRequest request) {
        return respond(ex, Problems.of(HttpStatus.CONFLICT, "concurrent_modification",
                "Someone else changed this record in the meantime. Reload it and try again."), request);
    }

    @ExceptionHandler(DuplicateKeyException.class)
    public ResponseEntity<Object> handleDuplicate(DuplicateKeyException ex, WebRequest request) {
        log.debug("Duplicate key", ex);
        // a unique constraint can stand for a business rule (journal_reverses_journal_id_key: already reversed)
        ProblemDetail problem = SqlStateProblems.problemFor(ex).orElseGet(() ->
                Problems.of(HttpStatus.CONFLICT, "duplicate", "A record with the same key already exists."));
        return respond(ex, problem, request);
    }

    @ExceptionHandler(EmptyResultDataAccessException.class)
    public ResponseEntity<Object> handleEmptyResult(EmptyResultDataAccessException ex, WebRequest request) {
        return respond(ex, Problems.of(HttpStatus.NOT_FOUND, "not_found", Problems.defaultDetail(HttpStatus.NOT_FOUND)),
                request);
    }

    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<Object> handleAccessDenied(AccessDeniedException ex, WebRequest request) {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || TRUST_RESOLVER.isAnonymous(authentication)) {
            return respond(ex, Problems.of(HttpStatus.UNAUTHORIZED, "unauthorized",
                    Problems.defaultDetail(HttpStatus.UNAUTHORIZED)), request);
        }
        return respond(ex, Problems.of(HttpStatus.FORBIDDEN, "forbidden", Problems.defaultDetail(HttpStatus.FORBIDDEN)),
                request);
    }

    @ExceptionHandler(AuthenticationException.class)
    public ResponseEntity<Object> handleAuthentication(AuthenticationException ex, WebRequest request) {
        return respond(ex, Problems.of(HttpStatus.UNAUTHORIZED, "unauthorized",
                Problems.defaultDetail(HttpStatus.UNAUTHORIZED)), request);
    }

    @ExceptionHandler(TenantNotBoundException.class)
    public ResponseEntity<Object> handleTenantNotBound(TenantNotBoundException ex, WebRequest request) {
        return respond(ex, Problems.of(HttpStatus.UNAUTHORIZED, "tenant_required",
                "This endpoint needs a signed-in workspace session."), request);
    }

    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<Object> handleConstraintViolation(ConstraintViolationException ex, WebRequest request) {
        List<InvalidField> errors = ex.getConstraintViolations().stream()
                .map(v -> new InvalidField(leafName(v), v.getMessage()))
                .toList();
        return respond(ex, Problems.validation(errors), request);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Object> handleUnexpected(Exception ex, WebRequest request) {
        if (DisconnectedClientHelper.isClientDisconnectedException(ex)) {
            log.debug("Client disconnected: {}", ex.toString());
            return null;
        }
        // database invariants (MZ001..MZ009 and their named constraints) are business rules, not server errors
        Optional<ProblemDetail> databaseRule = SqlStateProblems.problemFor(ex);
        if (databaseRule.isPresent()) {
            log.debug("Database rule rejected the request: {}", databaseRule.get().getProperties());
            return respond(ex, databaseRule.get(), request);
        }
        String errorId = UUID.randomUUID().toString();
        log.error("Unhandled error {} on {}", errorId, describe(request), ex);
        ProblemDetail problem = Problems.of(HttpStatus.INTERNAL_SERVER_ERROR, "internal_error",
                Problems.defaultDetail(HttpStatus.INTERNAL_SERVER_ERROR));
        problem.setProperty("errorId", errorId);
        return respond(ex, problem, request);
    }

    // --- Spring MVC exceptions with a richer body than the defaults -------------------------------------------------

    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(MethodArgumentNotValidException ex,
            HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        List<InvalidField> errors = new ArrayList<>();
        ex.getBindingResult().getFieldErrors().forEach(fe -> errors.add(new InvalidField(fe.getField(), message(fe))));
        ex.getBindingResult().getGlobalErrors()
                .forEach(ge -> errors.add(new InvalidField(ge.getObjectName(), message(ge))));
        return handleExceptionInternal(ex, Problems.validation(errors), headers, HttpStatus.BAD_REQUEST, request);
    }

    @Override
    protected ResponseEntity<Object> handleHandlerMethodValidationException(HandlerMethodValidationException ex,
            HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        List<InvalidField> errors = new ArrayList<>();
        for (ParameterValidationResult result : ex.getParameterValidationResults()) {
            MethodParameter parameter = result.getMethodParameter();
            boolean body = parameter.hasParameterAnnotation(RequestBody.class);
            String name = parameterName(parameter);
            if (result instanceof ParameterErrors parameterErrors) {
                for (FieldError fe : parameterErrors.getFieldErrors()) {
                    errors.add(new InvalidField(body ? fe.getField() : name + "." + fe.getField(), message(fe)));
                }
                for (ObjectError ge : parameterErrors.getGlobalErrors()) {
                    errors.add(new InvalidField(name, message(ge)));
                }
            } else {
                for (MessageSourceResolvable error : result.getResolvableErrors()) {
                    errors.add(new InvalidField(name, error.getDefaultMessage()));
                }
            }
        }
        ex.getCrossParameterValidationResults()
                .forEach(error -> errors.add(new InvalidField("", error.getDefaultMessage())));
        return handleExceptionInternal(ex, Problems.validation(errors), headers, HttpStatus.BAD_REQUEST, request);
    }

    @Override
    protected ResponseEntity<Object> handleTypeMismatch(TypeMismatchException ex, HttpHeaders headers,
            HttpStatusCode status, WebRequest request) {
        String field = ex.getPropertyName() != null ? ex.getPropertyName() : "value";
        return handleExceptionInternal(ex, Problems.validation(List.of(new InvalidField(field, expected(ex)))), headers,
                HttpStatus.BAD_REQUEST, request);
    }

    @Override
    protected ResponseEntity<Object> handleMissingServletRequestParameter(MissingServletRequestParameterException ex,
            HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        return handleExceptionInternal(ex,
                Problems.validation(List.of(new InvalidField(ex.getParameterName(), "is required"))), headers,
                HttpStatus.BAD_REQUEST, request);
    }

    /** A missing multipart part (an upload without its file) is a missing field, like a missing parameter. */
    @Override
    protected ResponseEntity<Object> handleMissingServletRequestPart(MissingServletRequestPartException ex,
            HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        return handleExceptionInternal(ex,
                Problems.validation(List.of(new InvalidField(ex.getRequestPartName(), "is required"))), headers,
                HttpStatus.BAD_REQUEST, request);
    }

    @Override
    protected ResponseEntity<Object> handleHttpMessageNotReadable(HttpMessageNotReadableException ex,
            HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        return handleExceptionInternal(ex, Problems.of(HttpStatus.BAD_REQUEST, "malformed_request",
                "The request body is missing or is not valid JSON."), headers, HttpStatus.BAD_REQUEST, request);
    }

    /**
     * Last step for every response of this advice, framework-built bodies included (e.g. 404 for unknown routes): every
     * problem leaving it, Spring's defaults too, carries a {@code code}.
     */
    @Override
    protected ResponseEntity<Object> createResponseEntity(Object body, HttpHeaders headers, HttpStatusCode statusCode,
            WebRequest request) {
        if (body instanceof ProblemDetail problem) {
            String path = request instanceof ServletWebRequest servlet ? servlet.getRequest().getRequestURI() : null;
            Problems.complete(problem, statusCode, path);
        }
        return super.createResponseEntity(body, headers, statusCode, request);
    }

    // --- helpers ----------------------------------------------------------------------------------------------------

    private ResponseEntity<Object> respond(Exception ex, ProblemDetail problem, WebRequest request) {
        return handleExceptionInternal(ex, problem, new HttpHeaders(), HttpStatusCode.valueOf(problem.getStatus()),
                request);
    }

    private static String message(ObjectError error) {
        return error.getDefaultMessage() != null ? error.getDefaultMessage() : "is invalid";
    }

    private static String expected(TypeMismatchException ex) {
        Class<?> type = ex.getRequiredType();
        if (type == null) {
            return "has an invalid format";
        }
        if (type.isEnum()) {
            return "must be one of " + String.join(", ",
                    Arrays.stream(type.getEnumConstants()).map(c -> ((Enum<?>) c).name()).toList());
        }
        if (type == UUID.class) {
            return "must be a UUID";
        }
        if (Number.class.isAssignableFrom(type) || (type.isPrimitive() && type != boolean.class)) {
            return "must be a number";
        }
        return "must be a valid " + type.getSimpleName();
    }

    private static String parameterName(MethodParameter parameter) {
        RequestParam requestParam = parameter.getParameterAnnotation(RequestParam.class);
        String explicit = requestParam != null ? firstNonEmpty(requestParam.name(), requestParam.value()) : "";
        if (explicit.isEmpty()) {
            PathVariable pathVariable = parameter.getParameterAnnotation(PathVariable.class);
            explicit = pathVariable != null ? firstNonEmpty(pathVariable.name(), pathVariable.value()) : "";
        }
        if (explicit.isEmpty()) {
            RequestHeader requestHeader = parameter.getParameterAnnotation(RequestHeader.class);
            explicit = requestHeader != null ? firstNonEmpty(requestHeader.name(), requestHeader.value()) : "";
        }
        if (!explicit.isEmpty()) {
            return explicit;
        }
        String name = parameter.getParameterName();
        return name != null ? name : "arg" + parameter.getParameterIndex();
    }

    private static String firstNonEmpty(String first, String second) {
        return !first.isEmpty() ? first : second;
    }

    private static String leafName(ConstraintViolation<?> violation) {
        String leaf = null;
        for (Path.Node node : violation.getPropertyPath()) {
            if (node.getName() != null) {
                leaf = node.getName();
            }
        }
        return leaf != null ? leaf : violation.getPropertyPath().toString();
    }

    private static String describe(WebRequest request) {
        if (request instanceof ServletWebRequest servlet) {
            return servlet.getRequest().getMethod() + " " + servlet.getRequest().getRequestURI();
        }
        return request.getDescription(false);
    }
}
