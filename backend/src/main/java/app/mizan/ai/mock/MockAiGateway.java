package app.mizan.ai.mock;

import app.mizan.ai.AiHashes;
import app.mizan.ai.AiMode;
import app.mizan.ai.AiOutcome;
import app.mizan.ai.AiProvenance;
import app.mizan.ai.AiRequest;
import app.mizan.ai.AiUsage;
import app.mizan.ai.config.AiModuleProperties;
import app.mizan.ai.fixtures.Fixture;
import app.mizan.ai.fixtures.FixtureStore;
import app.mizan.ai.metering.Answer;
import app.mizan.ai.metering.MeteredGateway;
import app.mizan.ai.metering.PriceTable;
import java.time.LocalDate;
import java.util.Optional;
import java.util.Random;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/** Replays fixtures; an unseen input gets the feature's deterministic offline baseline, labelled as such. */
public final class MockAiGateway extends MeteredGateway {

    private static final Logger log = LoggerFactory.getLogger(MockAiGateway.class);

    private final FixtureStore fixtures;
    private final AiModuleProperties.Mock mock;
    private final PriceTable prices;
    private final JsonMapper json;

    public MockAiGateway(Support support, FixtureStore fixtures, AiModuleProperties.Mock mock, PriceTable prices,
            JsonMapper json) {
        super(AiMode.MOCK, support);
        this.fixtures = fixtures;
        this.mock = mock;
        this.prices = prices;
        this.json = json;
    }

    @Override
    protected <T> Answer<T> answer(AiRequest<T> request) {
        pause(request.context().scenarioKey(), request.context().turn());
        Optional<FixtureStore.Match> match = fixtures.find(request.context().useCase(), request.context().scenarioKey(),
                request.context().turn(), request.context().promptVersion(), AiHashes.requestSha256(request.prompt()),
                !"authored".equals(mock.prefer()));
        return match.map(found -> replay(request, found)).orElseGet(() -> baseline(request));
    }

    private <T> Answer<T> replay(AiRequest<T> request, FixtureStore.Match match) {
        Fixture fixture = match.fixture();
        Fixture.Turn turn = match.turn();
        AiProvenance provenance = fixture.recorded() ? AiProvenance.RECORDED : AiProvenance.AUTHORED;
        AiUsage usage = turn.usage() == null ? AiUsage.UNKNOWN : turn.usage();
        // only a recording was answered by a model; an authored fixture names none
        String model = fixture.recorded() ? fixture.recordedWith().model() : null;
        Long cost = fixture.recorded() ? prices.costUsdMicros(model, usage) : null;
        LocalDate recordedOn = fixture.recorded() ? LocalDate.parse(fixture.recordedWith().date()) : null;
        AiOutcome outcome = switch (String.valueOf(turn.stopReason())) {
            case "refusal" -> AiOutcome.REFUSED;
            case "max_tokens" -> AiOutcome.MAX_TOKENS;
            default -> AiOutcome.OK;
        };
        T value = null;
        String detail = null;
        if (outcome == AiOutcome.OK) {
            try {
                value = json.treeToValue(turn.output(), request.outputType());
            } catch (JacksonException e) {
                log.warn("AI fixture {}/{} turn {} does not read as {}", fixture.useCase(), fixture.scenarioKey(),
                        turn.turn(), request.outputType().getSimpleName());
            }
            if (value == null) {
                outcome = AiOutcome.ERROR;
                detail = "unparseable_output";
            }
        }
        return new Answer<>(value, outcome, detail, provenance, model, false, turn.stopReason(),
                turn.refusalCategory(), usage, cost, recordedOn);
    }

    private static <T> Answer<T> baseline(AiRequest<T> request) {
        T value = request.offlineBaseline().get();
        return value == null ? Answer.none(AiOutcome.ERROR, "no_baseline", AiProvenance.BASELINE)
                : new Answer<>(value, AiOutcome.OK, null, AiProvenance.BASELINE, null, false, null, null,
                        AiUsage.UNKNOWN, null, null);
    }

    /** A seeded delay, so a mock run is reproducible. */
    private void pause(String scenarioKey, int turn) {
        int max = mock.latencyMs().max();
        if (max <= 0) {
            return;
        }
        int min = Math.min(Math.max(0, mock.latencyMs().min()), max);
        try {
            Thread.sleep(min + new Random((scenarioKey + turn).hashCode()).nextInt(max - min + 1));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
