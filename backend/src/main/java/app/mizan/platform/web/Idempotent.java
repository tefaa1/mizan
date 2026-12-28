package app.mizan.platform.web;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * On a controller method that creates something from outside input (uploads, webhooks, portal commands): the request
 * must carry an {@code Idempotency-Key} header (400 {@code idempotency_key_required} without one). The first response
 * is stored in {@code idempotency_key} with a fingerprint of the request; the same key with the same request replays
 * that response, the same key with another request answers 422 {@code idempotency_key_reused} (SPEC 2.4). Keys are
 * kept 24 hours, per tenant and {@link #scope()}.
 *
 * <p>Enforced by the platform's interceptor (P2).
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface Idempotent {

    /** Name space of the keys; defaults to the HTTP method and route pattern, e.g. {@code POST /api/import-files}. */
    String scope() default "";
}
