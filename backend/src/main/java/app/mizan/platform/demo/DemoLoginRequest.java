package app.mizan.platform.demo;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * @param persona  key of the persona to sign in as, e.g. {@code owner}
 * @param scenario r2b 6.6: the demo scenario ({@code going-live} default, {@code month-end}); 404
 *                 {@code unknown_scenario} when no seed exists for it
 */
public record DemoLoginRequest(@NotBlank @Size(max = 64) String persona,
        @Pattern(regexp = "^[a-z][a-z0-9-]{2,30}$") String scenario) {

    public DemoLoginRequest(String persona) {
        this(persona, null);
    }
}
