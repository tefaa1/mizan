package app.mizan.platform.demo;

import app.mizan.platform.security.ConditionalOnDemoMode;
import java.util.UUID;
import org.springframework.modulith.NamedInterface;
import org.springframework.stereotype.Component;

/**
 * The seed builder's access to the cloner role (r2b 9.1): the {@code month-end} SEED tenant is a clone of the
 * {@code going-live} seed that the builder drives forward and then freezes. Nothing else may create a SEED tenant.
 */
@NamedInterface("platform-demo")
@Component
@ConditionalOnDemoMode
public class SeedTenants {

    private final SandboxCloner cloner;

    SeedTenants(SandboxCloner cloner) {
        this.cloner = cloner;
    }

    /** Clones {@code seed} into the build tenant {@code target}; a tenant left by a failed build is deleted first. */
    public void cloneForBuild(UUID seed, UUID target, String name) {
        cloner.delete(target);
        cloner.cloneTenant(seed, target, name);
    }

    /** Freezes a built tenant as the SEED tenant of {@code scenario}. */
    public void promote(UUID target, String scenario) {
        cloner.promoteToSeed(target, scenario);
    }
}
