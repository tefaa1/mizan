package app.mizan.platform.security;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.context.annotation.Conditional;

/**
 * Registers the annotated component or bean method only in {@code app.auth.mode=demo} (the default): the demo endpoints
 * ({@code /api/demo/*}), the sandbox pool, the business-clock control (ADR-015). In {@code prod} they do not exist, so
 * their routes answer 404 exactly like an unknown route.
 */
@Target({ElementType.TYPE, ElementType.METHOD})
@Retention(RetentionPolicy.RUNTIME)
@Documented
@Conditional(AuthModeConditions.DemoMode.class)
public @interface ConditionalOnDemoMode {
}
