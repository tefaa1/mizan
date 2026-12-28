package app.mizan.ai.live;

import app.mizan.ai.AiMode;
import app.mizan.ai.AiOutcome;
import app.mizan.ai.AiPrompt;
import app.mizan.ai.AiProvenance;
import app.mizan.ai.AiRequest;
import app.mizan.ai.AiUsage;
import app.mizan.ai.config.AiModuleProperties;
import app.mizan.ai.fixtures.FixtureRecorder;
import app.mizan.ai.metering.Answer;
import app.mizan.ai.metering.MeteredGateway;
import app.mizan.ai.metering.PriceTable;
import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.errors.AnthropicServiceException;
import com.anthropic.errors.RateLimitException;
import com.anthropic.models.beta.messages.StructuredMessage;
import java.net.ConnectException;
import java.net.UnknownHostException;
import java.time.InstantSource;
import java.time.LocalDate;
import java.time.ZoneOffset;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The live adapter (r3.md 3.3). Bodies, headers and credentials are never logged; a refusal is never retried; three
 * consecutive errors open the circuit.
 */
public final class ClaudeAiGateway extends MeteredGateway {

    private static final Logger log = LoggerFactory.getLogger(ClaudeAiGateway.class);

    /** Deliberately low, so that the estimate of a prompt's tokens is not below the real number. */
    private static final int CHARS_PER_TOKEN = 2;

    private final AnthropicClient client;
    private final String model;
    private final int attempts;
    private final PriceTable prices;
    private final CircuitBreaker circuit;
    private final FixtureRecorder recorder;
    private final InstantSource clock;

    /** Credentials come from the SDK's own chain; {@code recorder} is null unless recording. */
    public static ClaudeAiGateway fromEnvironment(Support support, AiModuleProperties properties, PriceTable prices,
            FixtureRecorder recorder) {
        AnthropicClient client = AnthropicOkHttpClient.builder().fromEnv().maxRetries(properties.maxRetries())
                .timeout(properties.requestTimeout()).build();
        return new ClaudeAiGateway(support, client, properties, prices, recorder, InstantSource.system());
    }

    ClaudeAiGateway(Support support, AnthropicClient client, AiModuleProperties properties, PriceTable prices,
            FixtureRecorder recorder, InstantSource clock) {
        super(AiMode.LIVE, support);
        this.client = client;
        this.model = support.requestedModel();
        this.attempts = properties.maxRetries() + 1;
        this.prices = prices;
        this.recorder = recorder;
        this.clock = clock;
        this.circuit = new CircuitBreaker(properties.circuit().consecutiveFailures(), properties.circuit().openFor(),
                clock);
    }

    @Override
    protected <T> Answer<T> answer(AiRequest<T> request) {
        if (circuit.isOpen()) {
            return Answer.none(AiOutcome.FALLBACK_PATH, "circuit_open", AiProvenance.LIVE);
        }
        Answer<T> answer = send(request);
        circuit.record(answer.outcome() == AiOutcome.ERROR);
        if (recorder != null && (answer.outcome() == AiOutcome.OK || answer.outcome() == AiOutcome.REFUSED)) {
            recorder.record(request, answer, LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC));
        }
        return answer;
    }

    private <T> Answer<T> send(AiRequest<T> request) {
        try {
            StructuredMessage<T> message = client.beta().messages().create(ClaudeRequests.structured(model, request));
            Answer<T> answer = ClaudeResponses.map(message, prices);
            log.debug("AI cache read tokens: {}", answer.usage().cacheReadTokens());
            return answer;
        } catch (RateLimitException e) {
            return error("rate_limited");
        } catch (AnthropicServiceException e) {
            return error("http_" + e.statusCode());
        } catch (RuntimeException e) {
            log.warn("AI transport error: {}", e.getClass().getSimpleName());
            return neverSent(e) ? error("unreachable")
                    : Answer.failed(AiOutcome.ERROR, "transport", worstCase(request));
        }
    }

    private static boolean neverSent(Throwable failure) {
        for (Throwable t = failure; t != null; t = t.getCause()) {
            if (t instanceof ConnectException || t instanceof UnknownHostException) {
                return true;
            }
        }
        return false;
    }

    /** A request without an answer (a timeout) may have been billed for all its output, once per attempt. */
    private Long worstCase(AiRequest<?> request) {
        AiPrompt prompt = request.prompt();
        long chars = prompt.system().length() + prompt.userContent().length()
                + prompt.staticBlocks().stream().mapToLong(String::length).sum();
        return prices.ceilingUsdMicros(new AiUsage(chars / CHARS_PER_TOKEN, (long) request.maxTokens(), null, null,
                null)) * attempts;
    }

    private static <T> Answer<T> error(String detail) {
        return Answer.none(AiOutcome.ERROR, detail, AiProvenance.LIVE);
    }
}
