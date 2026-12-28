package app.mizan.ai.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import app.mizan.platform.ai.AiMode;
import app.mizan.platform.ai.AiProperties;
import java.util.Map;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** Mode resolution and the startup failures of r3.md 3.2. */
class AiRuntimeTest {

    private static final Optional<String> NONE = Optional.empty();
    private static final Optional<String> ENV = Optional.of("env");

    @Test
    void autoIsLiveOnlyWithACredentialAndMockNeverNeedsOne() {
        assertThat(AiRuntime.resolve(AiMode.AUTO, false, false, NONE)).isEqualTo(app.mizan.ai.AiMode.MOCK);
        assertThat(AiRuntime.resolve(AiMode.AUTO, false, false, ENV)).isEqualTo(app.mizan.ai.AiMode.LIVE);
        assertThat(AiRuntime.resolve(AiMode.MOCK, false, false, ENV)).isEqualTo(app.mizan.ai.AiMode.MOCK);
        assertThat(AiRuntime.resolve(AiMode.LIVE, true, false, ENV)).isEqualTo(app.mizan.ai.AiMode.LIVE);
        assertThat(AiRuntime.resolve(AiMode.MOCK, false, true, NONE)).isEqualTo(app.mizan.ai.AiMode.MOCK);
    }

    @Test
    void aLiveModelWithoutAPriceFailsTheStartup() {
        var priced = new AiProperties(AiMode.LIVE, "claude-opus-5-5");
        AiModuleProperties prices = new Binder(new MapConfigurationPropertySource(Map.of(
                "app.ai.prices[claude-opus-5-5].input", "4"))).bindOrCreate("app.ai", AiModuleProperties.class);
        assertThat(new AiRuntime(priced, prices, false, ENV).mode()).isEqualTo(app.mizan.ai.AiMode.LIVE);
        assertThatThrownBy(() -> new AiRuntime(new AiProperties(AiMode.LIVE, "unlisted"), prices, false, ENV))
                .hasMessageContaining("unlisted").hasMessageContaining("price");
        assertThat(new AiRuntime(new AiProperties(AiMode.MOCK, "unlisted"), prices, false, NONE).model())
                .isEqualTo("unlisted");
    }

    @Test
    void impossibleCombinationsFailTheStartup() {
        assertThatThrownBy(() -> AiRuntime.resolve(AiMode.LIVE, false, false, NONE)).hasMessageContaining("credential");
        assertThatThrownBy(() -> AiRuntime.resolve(AiMode.AUTO, true, false, NONE)).hasMessageContaining("record");
        assertThatThrownBy(() -> AiRuntime.resolve(AiMode.MOCK, true, false, ENV)).hasMessageContaining("record");
        assertThatThrownBy(() -> AiRuntime.resolve(AiMode.LIVE, false, true, ENV)).hasMessageContaining("hosted");
        assertThatThrownBy(() -> AiRuntime.resolve(AiMode.AUTO, false, true, NONE)).hasMessageContaining("hosted");
    }
}
