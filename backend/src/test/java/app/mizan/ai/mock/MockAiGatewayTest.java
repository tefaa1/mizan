package app.mizan.ai.mock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import app.mizan.ai.AiAvailability;
import app.mizan.ai.AiGuard;
import app.mizan.ai.AiHashes;
import app.mizan.ai.AiOutcome;
import app.mizan.ai.AiProvenance;
import app.mizan.ai.AiRequest;
import app.mizan.ai.AiResult;
import app.mizan.ai.AiTestRequests;
import app.mizan.ai.AiTestRequests.Output;
import app.mizan.ai.AiTestRequests.Sign;
import app.mizan.ai.config.AiModuleProperties;
import app.mizan.ai.fixtures.FixtureStore;
import app.mizan.ai.metering.AiCallRepository;
import app.mizan.ai.metering.MeteredGateway;
import app.mizan.ai.metering.PriceTable;
import app.mizan.ai.trace.JdbcTraceSink;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import tools.jackson.databind.json.JsonMapper;

/** Fixture replay, provenance badges, stale fixtures and the offline baseline (r3.md 3.4). */
class MockAiGatewayTest {

    private final JsonMapper json = JsonMapper.builder().build();
    private final AiRequest<Output> request = AiTestRequests.request("layout");

    @Test
    void anAuthoredFixtureIsReplayedAndNeverClaimsAModel() {
        AiResult<Output> result = gateway(Map.of("template-draft/a.json", fixture(request, "authored")))
                .call(request);

        assertThat(result.value().sign()).isEqualTo(Sign.AS_IS);
        assertThat(result.meta().provenance()).isEqualTo(AiProvenance.AUTHORED);
        assertThat(result.meta().badge()).isEqualTo("Hand-authored fixture");
        assertThat(result.meta().answeredModel()).isNull();
        assertThat(result.meta().costUsdMicros()).isNull();
        assertThat(result.meta().usage().inputTokens()).isNull();
    }

    @Test
    void unseenOrStaleInputGetsTheBaseline() {
        MeteredGateway gateway = gateway(Map.of("template-draft/a.json", fixture(request, "authored")
                .replace(AiHashes.requestSha256(request.prompt()), "0000")));

        for (AiRequest<Output> each : java.util.List.of(request, AiTestRequests.request("another layout"))) {
            AiResult<Output> result = gateway.call(each);
            assertThat(result.value()).isEqualTo(AiTestRequests.BASELINE);
            assertThat(result.meta().outcome()).isEqualTo(AiOutcome.OK);
            assertThat(result.meta().badge()).isEqualTo("Offline baseline");
        }
    }

    @Test
    void aBadFixtureFailsTheStartupAndTheSetVersionFollowsTheBytes() {
        String good = fixture(request, "authored");
        assertThatThrownBy(() -> store(Map.of("match-suggest/a.json", good))).hasMessageContaining("not valid");
        assertThatThrownBy(() -> store(Map.of("template-draft/a.json", good.replace("\"authoredBy\"", "\"x\""))))
                .hasMessageContaining("not valid");
        assertThatThrownBy(() -> store(Map.of("template-draft/a.json", "{"))).hasMessageContaining("not valid");
        assertThat(store(Map.of("template-draft/a.json", good)).setVersion()).hasSize(12)
                .isNotEqualTo(store(Map.of("template-draft/a.json", good + " ")).setVersion());
    }

    private FixtureStore store(Map<String, String> files) {
        Map<String, byte[]> bytes = new java.util.TreeMap<>();
        files.forEach((path, text) -> bytes.put(path, text.getBytes(StandardCharsets.UTF_8)));
        return new FixtureStore(json, bytes);
    }

    private MeteredGateway gateway(Map<String, String> files) {
        AiModuleProperties properties = new Binder(new MapConfigurationPropertySource(
                Map.of("app.ai.mock.latency-ms.max", "0"))).bindOrCreate("app.ai", AiModuleProperties.class);
        AiGuard guard = mock(AiGuard.class);
        when(guard.availability(any())).thenReturn(AiAvailability.AVAILABLE);
        return new MockAiGateway(new MeteredGateway.Support(guard, mock(JdbcTraceSink.class),
                mock(AiCallRepository.class), "claude-opus-5-5", "set"), store(files), properties.mock(),
                new PriceTable(properties), json);
    }

    private static String fixture(AiRequest<?> request, String provenance) {
        return """
                {"useCase":"template-draft","scenarioKey":"%s","promptVersion":"%s","provenance":"%s",
                 "authoredBy":"test","recordedWith":null,"usage":null,
                 "turns":[{"turn":1,"requestSha256":"%s","stopReason":"end_turn",
                           "final":{"sign":"AS_IS","column":"B","row":2,"names":[]}}]}
                """.formatted(request.context().scenarioKey(), request.context().promptVersion(), provenance,
                AiHashes.requestSha256(request.prompt()));
    }
}
