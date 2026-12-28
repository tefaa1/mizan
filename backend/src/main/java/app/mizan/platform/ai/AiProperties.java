package app.mizan.platform.ai;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The AI switch ({@code app.ai.*}, ADR-014).
 *
 * @param mode  {@code off} (default), {@code mock}, {@code live} or {@code auto}; every mode but {@code off} needs an
 *              {@link AiStatusProvider} bean
 * @param model the model id the gateway uses in live mode (reported by the provider, not by the platform)
 */
@ConfigurationProperties("app.ai")
public record AiProperties(@DefaultValue("off") AiMode mode, String model) {

    public AiProperties {
        if (mode == null) {
            mode = AiMode.OFF;
        }
    }

    /** True unless the switch is off. */
    public boolean enabled() {
        return mode != AiMode.OFF;
    }
}
