package app.mizan.ai.live;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.when;

import app.mizan.ai.AiAvailability;
import app.mizan.ai.AiGuard;
import app.mizan.ai.AiHashes;
import app.mizan.ai.AiOutcome;
import app.mizan.ai.AiPrompt;
import app.mizan.ai.AiProvenance;
import app.mizan.ai.AiRequest;
import app.mizan.ai.AiResult;
import app.mizan.ai.AiTestRequests;
import app.mizan.ai.AiTestRequests.Output;
import app.mizan.ai.AiTestRequests.Sign;
import app.mizan.ai.config.AiModuleProperties;
import app.mizan.ai.metering.AiCallRepository;
import app.mizan.ai.metering.MeteredGateway;
import app.mizan.ai.metering.PriceTable;
import app.mizan.ai.trace.JdbcTraceSink;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.sun.net.httpserver.HttpServer;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The live adapter against a local fake server: no network, no real credential, and no answer here came from a model.
 */
class ClaudeRequestShapeTest {

    private record Reply(int status, String body) {
    }

    private final JsonMapper json = JsonMapper.builder().build();
    private final Deque<Reply> replies = new ArrayDeque<>();
    private final List<JsonNode> requests = new ArrayList<>();
    private final List<String> betas = new ArrayList<>();
    private HttpServer server;
    private Instant now = Instant.parse("2026-12-02T10:00:00Z");
    private final AiCallRepository calls = mock(AiCallRepository.class);
    private ClaudeAiGateway gateway;

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
        server.createContext("/", exchange -> {
            requests.add(json.readTree(exchange.getRequestBody().readAllBytes()));
            betas.add(String.join(",", exchange.getRequestHeaders().getOrDefault("anthropic-beta", List.of())));
            Reply reply = replies.size() > 1 ? replies.poll() : replies.peek();
            byte[] body = reply.body().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(reply.status(), body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        AiModuleProperties properties = new Binder(new MapConfigurationPropertySource(Map.of(
                "app.ai.prices[claude-opus-5-5].input", "4", "app.ai.prices[claude-opus-5-5].output", "20",
                "app.ai.prices[claude-opus-5-5].cache-read", "0.2", "app.ai.prices[claude-opus-5-5].cache-write-5m", "5",
                "app.ai.prices[claude-opus-4-8].input", "5", "app.ai.prices[claude-opus-4-8].output", "25",
                "app.ai.prices[claude-opus-4-8].cache-read", "0.5",
                "app.ai.prices[claude-opus-4-8].cache-write-5m", "6.25")))
                .bindOrCreate("app.ai", AiModuleProperties.class);
        AiGuard guard = mock(AiGuard.class);
        when(guard.availability(any())).thenReturn(AiAvailability.AVAILABLE);
        gateway = new ClaudeAiGateway(new MeteredGateway.Support(guard, mock(JdbcTraceSink.class), calls,
                "claude-opus-5-5", "none"),
                AnthropicOkHttpClient.builder().baseUrl("http://127.0.0.1:" + server.getAddress().getPort())
                        .apiKey("test-placeholder-not-a-key").maxRetries(0).build(),
                properties, new PriceTable(properties), null, () -> now);
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void theRequestCarriesExactlyTheAgreedShape() {
        replies.add(new Reply(200, message("end_turn", text(), usage(""), "null")));

        AiResult<Output> result = gateway.call(AiTestRequests.request("masked input"));

        JsonNode request = requests.getFirst();
        assertThat(request.path("model").asString()).isEqualTo("claude-opus-5-5");
        assertThat(request.path("max_tokens").asInt()).isEqualTo(16000);
        assertThat(request.path("thinking").path("type").asString()).isEqualTo("adaptive");
        assertThat(request.path("output_config").path("effort").asString()).isEqualTo("high");
        assertThat(request.path("output_config").path("format").path("type").asString()).isEqualTo("json_schema");
        assertThat(request.path("fallbacks").asString()).isEqualTo("default");
        assertThat(betas.getFirst()).contains("server-side-fallback");
        for (String forbidden : List.of("temperature", "top_p", "top_k", "tools", "tool_choice", "stream")) {
            assertThat(request.has(forbidden)).as(forbidden).isFalse();
        }
        assertThat(request.path("thinking").has("budget_tokens")).isFalse();
        JsonNode system = request.path("system");
        assertThat(system.size()).isEqualTo(3);
        assertThat(system.get(0).has("cache_control")).isFalse();
        assertThat(system.get(1).has("cache_control")).isFalse();
        assertThat(system.get(2).path("cache_control").path("type").asString()).isEqualTo("ephemeral");
        assertThat(request.path("messages").size()).isEqualTo(1);
        assertThat(request.path("messages").get(0).path("content").toString()).contains("masked input")
                .doesNotContain("cache_control");

        assertThat(result.value()).isEqualTo(new Output(Sign.NEGATE, "C", 3, List.of("a")));
        assertThat(result.meta().outcome()).isEqualTo(AiOutcome.OK);
        assertThat(result.meta().provenance()).isEqualTo(AiProvenance.LIVE);
        assertThat(result.meta().badge()).isEqualTo("Live · claude-opus-5-5 · effort high");
        // 1000 x 4 + 500 x 20 + 200 x 0.2 + 100 x 5; the 300 thinking tokens are inside the output tokens
        assertThat(result.meta().costUsdMicros()).isEqualTo(14_540);
        assertThat(result.meta().usage().thinkingTokens()).isEqualTo(300);
    }

    @Test
    void thePrefixIsByteStableAcrossInputs() {
        replies.add(new Reply(200, message("end_turn", text(), usage(""), "null")));
        gateway.call(AiTestRequests.request("one"));
        gateway.call(AiTestRequests.request("two"));

        assertThat(requests.get(0).path("system")).isEqualTo(requests.get(1).path("system"));
        assertThat(AiHashes.prefixSha256(AiTestRequests.request("one").prompt()))
                .isEqualTo(AiHashes.prefixSha256(AiTestRequests.request("two").prompt()));
    }

    @Test
    void refusalAndMaxTokensGiveNoValue() {
        replies.add(new Reply(200, message("refusal", "", usage(""),
                "{\"type\":\"refusal\",\"category\":\"cyber\",\"explanation\":null}")));
        replies.add(new Reply(200, message("max_tokens", "{\"type\":\"text\",\"text\":\"{\\\"sig\"}", usage(""), "null")));

        AiResult<Output> refused = gateway.call(AiTestRequests.request("a"));
        AiResult<Output> truncated = gateway.call(AiTestRequests.request("b"));

        assertThat(refused.value()).isNull();
        assertThat(refused.meta().outcome()).isEqualTo(AiOutcome.REFUSED);
        assertThat(refused.meta().refusalCategory()).isEqualTo("cyber");
        assertThat(truncated.value()).isNull();
        assertThat(truncated.meta().outcome()).isEqualTo(AiOutcome.MAX_TOKENS);
        assertThat(requests).as("a refusal is never retried").hasSize(2);
    }

    @Test
    void aFallbackIsReportedAndEveryIterationIsPricedAtItsOwnModel() {
        String iterations = """
                ,"iterations":[
                {"type":"message","model":"claude-opus-5-5","input_tokens":100,"output_tokens":10,"cache_read_input_tokens":0,"cache_creation_input_tokens":0,"cache_creation":null},
                {"type":"fallback_message","model":"claude-opus-4-8","input_tokens":100,"output_tokens":10,"cache_read_input_tokens":0,"cache_creation_input_tokens":0,"cache_creation":null}]""";
        replies.add(new Reply(200, message("end_turn", text(), usage(iterations), "null")
                .replace("\"model\":\"claude-opus-5-5\",\"content\"", "\"model\":\"claude-opus-4-8\",\"content\"")));

        AiResult<Output> result = gateway.call(AiTestRequests.request("a"));

        assertThat(result.meta().fallback()).isTrue();
        assertThat(result.meta().answeredModel()).isEqualTo("claude-opus-4-8");
        assertThat(result.meta().costUsdMicros()).isEqualTo(100 * 4 + 10 * 20 + 100 * 5 + 10 * 25);
    }

    @Test
    void errorsBecomeOutcomesAndThreeInARowOpenTheCircuit() {
        String error = "{\"type\":\"error\",\"error\":{\"type\":\"api_error\",\"message\":\"x\"}}";
        replies.add(new Reply(429, error));
        replies.add(new Reply(500, error));
        replies.add(new Reply(200, message("end_turn", "{\"type\":\"text\",\"text\":\"not json\"}", usage(""), "null")));

        assertThat(gateway.call(AiTestRequests.request("a")).meta().detail()).isEqualTo("rate_limited");
        assertThat(gateway.call(AiTestRequests.request("b")).meta().detail()).isEqualTo("http_500");
        assertThat(gateway.call(AiTestRequests.request("c")).meta().detail()).isEqualTo("unparseable_output");

        AiResult<Output> open = gateway.call(AiTestRequests.request("d"));
        assertThat(open.meta().outcome()).isEqualTo(AiOutcome.FALLBACK_PATH);
        assertThat(open.meta().detail()).isEqualTo("circuit_open");
        assertThat(requests).hasSize(3);

        now = now.plusSeconds(61);
        replies.clear();
        replies.add(new Reply(200, message("end_turn", text(), usage(""), "null")));
        assertThat(gateway.call(AiTestRequests.request("e")).meta().outcome()).isEqualTo(AiOutcome.OK);
    }

    @Test
    void aCallWithoutAKnownCostIsChargedToTheBudgetAtTheHighestPrice() {
        replies.add(new Reply(200, message("end_turn", text(), usage(""), "null")
                .replace("\"model\":\"claude-opus-5-5\",\"content\"", "\"model\":\"unlisted\",\"content\"")));
        assertThat(gateway.call(AiTestRequests.request("a")).meta().costUsdMicros()).isNull();
        // the highest price of each kind: 1000 x 5 + 500 x 25 + 200 x 0.5 + 100 x 6.25
        assertThat(charged()).isEqualTo(18_225L);

        replies.clear();
        replies.add(new Reply(500, "{\"type\":\"error\",\"error\":{\"type\":\"api_error\",\"message\":\"x\"}}"));
        gateway.call(AiTestRequests.request("b"));
        assertThat(charged()).as("an error answer is not billed").isNull();

        replies.clear();
        replies.add(new Reply(200, "cut off"));
        assertThat(gateway.call(AiTestRequests.request("c")).meta().detail()).isEqualTo("transport");
        assertThat(charged()).as("no answer, but all of the output may be billed").isGreaterThanOrEqualTo(16_000L * 25);

        replies.clear();
        replies.add(new Reply(200, message("end_turn", text(), usage(""), "null")));
        gateway.call(AiTestRequests.request("d")); // closes the breaker's count
        server.stop(0);
        gateway.call(AiTestRequests.request("e")); // on the pooled connection, which only now turns out to be dead
        assertThat(gateway.call(AiTestRequests.request("f")).meta().detail()).isEqualTo("unreachable");
        assertThat(charged()).as("never sent").isNull();
    }

    /** The budget argument of the last metered row. */
    private Long charged() {
        return mockingDetails(calls).getInvocations().stream().reduce((a, b) -> b).orElseThrow().getArgument(3, Long.class);
    }

    @Test
    void personalDataNeverReachesTheServer() {
        replies.add(new Reply(200, message("end_turn", text(), usage(""), "null")));

        AiResult<Output> result = gateway.call(AiTestRequests.request("paid by 01012345678"));

        assertThat(result.meta().outcome()).isEqualTo(AiOutcome.FALLBACK_PATH);
        assertThat(result.meta().detail()).isEqualTo("pii_detected");
        assertThat(requests).isEmpty();

        // a statement number that looks like an account number is refused too, unless the prompt names it
        assertThat(gateway.call(AiTestRequests.request("ref 2026112600")).meta().detail()).isEqualTo("pii_detected");
        AiRequest<Output> plain = AiTestRequests.request("ref 2026112600");
        assertThat(gateway.call(new AiRequest<>(plain.context(), new AiPrompt(plain.prompt().system(),
                plain.prompt().staticBlocks(), plain.prompt().userContent(), Set.of("2026112600")), plain.outputType(),
                plain.effort(), plain.maxTokens(), plain.offlineBaseline())).meta().outcome()).isEqualTo(AiOutcome.OK);
    }

    private static String text() {
        return "{\"type\":\"text\",\"text\":\"{\\\"sign\\\":\\\"NEGATE\\\",\\\"column\\\":\\\"C\\\",\\\"row\\\":3,"
                + "\\\"names\\\":[\\\"a\\\"]}\"}";
    }

    private static String usage(String iterations) {
        return "{\"input_tokens\":1000,\"output_tokens\":500,\"cache_read_input_tokens\":200,"
                + "\"cache_creation_input_tokens\":100,\"output_tokens_details\":{\"thinking_tokens\":300}" + iterations
                + "}";
    }

    private static String message(String stopReason, String content, String usage, String stopDetails) {
        return "{\"id\":\"msg_test\",\"type\":\"message\",\"role\":\"assistant\",\"model\":\"claude-opus-5-5\",\"content\":["
                + content + "],\"stop_reason\":\"" + stopReason + "\",\"stop_sequence\":null,\"stop_details\":"
                + stopDetails + ",\"usage\":" + usage + "}";
    }
}
