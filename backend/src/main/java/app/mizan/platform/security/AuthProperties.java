package app.mizan.platform.security;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Authentication settings ({@code app.auth.*}, ADR-015).
 *
 * @param mode            {@code demo} (default) or {@code prod}
 * @param personasEnabled whether the one-click persona logins ({@code GET /api/auth/personas},
 *                        {@code POST /api/auth/demo-login}) exist; unset = on in {@code demo}, off in {@code prod}.
 *                        {@code true} together with {@code prod} fails the startup (a deployment must never offer
 *                        password-less logins); {@code false} in {@code demo} switches them off while the rest of the
 *                        demo stays
 */
@ConfigurationProperties("app.auth")
public record AuthProperties(@DefaultValue("demo") AuthMode mode, Boolean personasEnabled) {

    public AuthProperties {
        if (mode == null) {
            mode = AuthMode.DEMO;
        }
        if (mode == AuthMode.PROD && Boolean.TRUE.equals(personasEnabled)) {
            throw new IllegalStateException("app.auth.personas-enabled=true is not allowed with app.auth.mode=prod: "
                    + "persona logins sign anyone in without a password and exist only in demo mode (ADR-015). Remove "
                    + "app.auth.personas-enabled or set app.auth.mode=demo.");
        }
    }

    /** The settings when nothing is configured: demo mode, persona logins on. */
    public static AuthProperties defaults() {
        return new AuthProperties(AuthMode.DEMO, null);
    }

    /** True in demo mode, where the demo endpoints, the sandbox pool and the business-clock control exist. */
    public boolean demo() {
        return mode == AuthMode.DEMO;
    }

    /** True when the persona-login beans and routes are registered: demo mode, unless switched off explicitly. */
    public boolean personaLoginEnabled() {
        return demo() && !Boolean.FALSE.equals(personasEnabled);
    }
}
