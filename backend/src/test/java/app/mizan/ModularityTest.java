package app.mizan;

import static org.assertj.core.api.Assertions.assertThat;

import app.mizan.platform.approvals.Approvals;
import app.mizan.platform.demo.SeedTemplateBuilder;
import app.mizan.platform.documents.Documents;
import app.mizan.platform.outbox.Outbox;
import app.mizan.platform.webhooks.Connectors;
import app.mizan.platform.webhooks.WebhookIntake;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.modulith.core.ApplicationModule;
import org.springframework.modulith.core.ApplicationModules;
import org.springframework.modulith.core.NamedInterface;

/**
 * Module boundaries (Spring Modulith): no cycles, and other modules use the platform only through its named
 * interfaces (SPEC 1.2). The platform's internals (demo sessions, the pool worker, the services behind the APIs)
 * stay invisible.
 */
class ModularityTest {

    private static final ApplicationModules MODULES = ApplicationModules.of(MizanApplication.class);

    @Test
    void modulesHaveNoCyclesAndRespectBoundaries() {
        MODULES.verify();
    }

    @Test
    void thePlatformExposesItsServicesThroughNamedInterfaces() {
        ApplicationModule platform = MODULES.getModuleByName("platform").orElseThrow();

        List<String> names = platform.getNamedInterfaces().stream().map(NamedInterface::getName).toList();
        assertThat(names).contains("platform-approvals", "platform-audit", "platform-calendar", "platform-documents",
                "platform-entity", "platform-events", "platform-ids", "platform-jobs", "platform-money",
                "platform-outbox", "platform-party", "platform-security", "platform-tenancy", "platform-time",
                "platform-web", "platform-webhooks", "platform-demo");

        for (Class<?> api : List.of(Approvals.class, Documents.class, Outbox.class, WebhookIntake.class,
                Connectors.class, SeedTemplateBuilder.class)) {
            assertThat(platform.getNamedInterfaces().stream().anyMatch(named -> named.contains(api)))
                    .as(api.getSimpleName() + " is part of a named interface").isTrue();
        }
    }

    @Test
    void theDemoInternalsAreNotExposed() {
        ApplicationModule platform = MODULES.getModuleByName("platform").orElseThrow();

        NamedInterface demo = platform.getNamedInterfaces().getByName("platform-demo").orElseThrow();
        assertThat(demo.contains(SeedTemplateBuilder.class)).isTrue();
        assertThat(demo.contains(app.mizan.platform.demo.SandboxRateLimiter.class)).isFalse();
    }
}
