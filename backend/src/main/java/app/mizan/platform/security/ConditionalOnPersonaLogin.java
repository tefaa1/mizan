package app.mizan.platform.security;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.context.annotation.Conditional;

/**
 * Registers the annotated component or bean method only when one-click persona logins are on
 * ({@link AuthProperties#personaLoginEnabled()}: demo mode, unless {@code app.auth.personas-enabled=false}).
 */
@Target({ElementType.TYPE, ElementType.METHOD})
@Retention(RetentionPolicy.RUNTIME)
@Documented
@Conditional(AuthModeConditions.PersonaLoginEnabled.class)
public @interface ConditionalOnPersonaLogin {
}
