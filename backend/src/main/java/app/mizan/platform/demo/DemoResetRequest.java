package app.mizan.platform.demo;

import jakarta.validation.constraints.Pattern;

/** r2b 6.6: {@code POST /api/demo/reset {scenario?}}; {@code going-live} by default. */
public record DemoResetRequest(@Pattern(regexp = "^[a-z][a-z0-9-]{2,30}$") String scenario) {
}
