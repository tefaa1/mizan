/**
 * The AI switch (ADR-014): {@link app.mizan.platform.ai.AiMode} ({@code app.ai.mode}, {@code off} by default and in
 * every R1/R2 deployment), the {@link app.mizan.platform.ai.AiStatusProvider} SPI an AI gateway implements, and the
 * {@link app.mizan.platform.ai.AiStatus} that {@code GET /api/meta/ai} reports. R1 ships no AI code: with the switch
 * off the platform answers exactly {@code {"mode":"off"}}, and any other mode without a provider fails the startup.
 *
 * <p>Exposed to the other application modules as the named interface {@code platform-ai}.
 */
@NamedInterface("platform-ai")
package app.mizan.platform.ai;

import org.springframework.modulith.NamedInterface;
