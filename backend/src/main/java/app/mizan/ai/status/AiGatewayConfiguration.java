package app.mizan.ai.status;

import app.mizan.ai.AiGateway;
import app.mizan.ai.AiGuard;
import app.mizan.ai.AiMode;
import app.mizan.ai.ConditionalOnAiEnabled;
import app.mizan.ai.config.AiModuleProperties;
import app.mizan.ai.config.AiRuntime;
import app.mizan.ai.fixtures.FixtureRecorder;
import app.mizan.ai.fixtures.FixtureStore;
import app.mizan.ai.live.ClaudeAiGateway;
import app.mizan.ai.metering.AiCallRepository;
import app.mizan.ai.metering.MeteredGateway;
import app.mizan.ai.metering.PriceTable;
import app.mizan.ai.mock.MockAiGateway;
import app.mizan.ai.trace.JdbcTraceSink;
import java.nio.file.Path;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

/** Picks the adapter of the resolved mode. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnAiEnabled
class AiGatewayConfiguration {

    @Bean
    AiGateway aiGateway(AiRuntime runtime, AiModuleProperties properties, AiGuard guard, JdbcTraceSink trace,
            AiCallRepository calls, FixtureStore fixtures, PriceTable prices, JsonMapper json) {
        MeteredGateway.Support support = new MeteredGateway.Support(guard, trace, calls, runtime.model(),
                fixtures.setVersion());
        if (runtime.mode() == AiMode.LIVE) {
            FixtureRecorder recorder = properties.record()
                    ? new FixtureRecorder(json, Path.of(properties.recordDir()), properties.recordCommit()) : null;
            return ClaudeAiGateway.fromEnvironment(support, properties, prices, recorder);
        }
        return new MockAiGateway(support, fixtures, properties.mock(), prices, json);
    }
}
