/**
 * The AI gateway (r3.md 3): one typed port ({@link app.mizan.ai.AiGateway}) with a live and a mock adapter, metering,
 * tracing, the switches and budgets, and the privacy primitives. The model proposes; Java decides. With
 * {@code app.ai.mode=off} the module defines no bean and no route.
 */
@ApplicationModule(displayName = "AI gateway", allowedDependencies = {"platform :: *"})
package app.mizan.ai;

import org.springframework.modulith.ApplicationModule;
