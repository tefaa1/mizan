package app.mizan.platform.ai;

import com.fasterxml.jackson.annotation.JsonValue;
import java.util.Locale;

/**
 * {@code app.ai.mode} (ADR-014, the shared AI gateway spec): how the optional AI features run.
 *
 * <ul>
 *   <li>{@link #OFF}: no AI anywhere; every AI surface is hidden and the platform reports {@code {"mode":"off"}}. The
 *       default, and the only mode R1 and R2 deploy.</li>
 *   <li>{@link #MOCK}: deterministic fixtures, no network, no key.</li>
 *   <li>{@link #LIVE}: the real model; fails without a key.</li>
 *   <li>{@link #AUTO}: live when a key is configured, mock otherwise.</li>
 * </ul>
 *
 * <p>Every mode but {@code off} needs an {@link AiStatusProvider} bean (the AI gateway); without one the startup fails.
 */
public enum AiMode {

    AUTO,
    LIVE,
    MOCK,
    OFF;

    /** The wire and configuration form: {@code auto}, {@code live}, {@code mock} or {@code off}. */
    @JsonValue
    public String setting() {
        return name().toLowerCase(Locale.ROOT);
    }
}
