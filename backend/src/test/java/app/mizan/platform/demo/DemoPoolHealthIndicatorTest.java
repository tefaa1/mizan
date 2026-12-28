package app.mizan.platform.demo;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.Status;

/** Readiness of the demo: DOWN while the seed is built, then while the background pool holds no WARM sandbox. */
class DemoPoolHealthIndicatorTest {

    @Test
    void reportsTheSeedBeforeThePool() {
        Health building = new DemoPoolHealthIndicator(pool(false, false)).health();

        assertThat(building.getStatus()).isEqualTo(Status.DOWN);
        assertThat(building.getDetails()).containsEntry("seed", "building");
    }

    @Test
    void isDownWithoutAWarmSandboxAndUpWithOne() {
        Health empty = new DemoPoolHealthIndicator(pool(true, false)).health();
        Health ready = new DemoPoolHealthIndicator(pool(true, true)).health();

        assertThat(empty.getStatus()).isEqualTo(Status.DOWN);
        assertThat(empty.getDetails()).containsEntry("warmSandboxes", 0);
        assertThat(ready.getStatus()).isEqualTo(Status.UP);
    }

    private static SandboxPool pool(boolean seedReady, boolean ready) {
        return new SandboxPool(null, null, null, null, null, null, null, null,
                app.mizan.platform.jobs.JobProperties.defaults()) {
            @Override
            boolean seedReady() {
                return seedReady;
            }

            @Override
            boolean ready() {
                return ready;
            }
        };
    }
}
