package app.mizan.platform.demo;

import org.springframework.modulith.NamedInterface;

/**
 * Tells the platform when the SEED tenant is complete. Sandboxes are clones of the seed, so the warm pool clones
 * nothing, and readiness ({@code /actuator/health/readiness}) stays DOWN, until every bean of this type reports ready.
 * Without such a bean the seed counts as ready (its platform rows come from the migrations).
 *
 * <p>Implemented by the seed builder; exposed to the other application modules as the named interface
 * {@code platform-demo}.
 */
@NamedInterface("platform-demo")
public interface SeedTemplateBuilder {

    /** True once the seed tenant holds everything a sandbox needs. Called often: keep it cheap. */
    boolean isReady();
}
