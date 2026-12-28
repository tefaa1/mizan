package app.mizan.platform.security;

import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.env.Environment;
import org.springframework.core.type.AnnotatedTypeMetadata;

/**
 * The conditions behind {@link ConditionalOnDemoMode} and {@link ConditionalOnPersonaLogin}. They bind
 * {@code app.auth.*} exactly like {@link AuthProperties} (relaxed names, case-insensitive enum values), so an invalid
 * mode or {@code personas-enabled=true} in {@code prod} fails the startup already while the configuration is read,
 * before any bean (database pools included) is created.
 */
public final class AuthModeConditions {

    private AuthModeConditions() {
    }

    /** {@code app.auth.*} of the environment, validated; the defaults when nothing is set. */
    public static AuthProperties resolve(Environment environment) {
        return Binder.get(environment)
                .bind("app.auth", Bindable.of(AuthProperties.class))
                .orElseGet(AuthProperties::defaults);
    }

    static final class DemoMode implements Condition {

        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            return resolve(context.getEnvironment()).demo();
        }
    }

    static final class PersonaLoginEnabled implements Condition {

        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            return resolve(context.getEnvironment()).personaLoginEnabled();
        }
    }
}
