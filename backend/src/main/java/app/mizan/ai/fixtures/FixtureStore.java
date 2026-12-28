package app.mizan.ai.fixtures;

import app.mizan.ai.AiHashes;
import app.mizan.ai.AiUseCase;
import app.mizan.ai.ConditionalOnAiEnabled;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/** Loads and checks every {@code ai-fixtures/<useCase>/*.json} at startup; a bad file fails the startup. */
@Component
@ConditionalOnAiEnabled
public class FixtureStore {

    /** A fixture turn that answers a request. */
    public record Match(Fixture fixture, Fixture.Turn turn) {
    }

    private static final Logger log = LoggerFactory.getLogger(FixtureStore.class);

    private final List<Fixture> fixtures = new ArrayList<>();
    private final String setVersion;

    @Autowired
    public FixtureStore(JsonMapper json) {
        this(json, load());
    }

    /** @param files path ({@code <useCase>/<file>.json}) to bytes */
    public FixtureStore(JsonMapper json, Map<String, byte[]> files) {
        ByteArrayOutputStream all = new ByteArrayOutputStream();
        new TreeMap<>(files).forEach((path, bytes) -> {
            all.writeBytes(path.getBytes(StandardCharsets.UTF_8));
            all.writeBytes(bytes);
            fixtures.add(parse(json, path, bytes));
        });
        this.setVersion = AiHashes.sha256(all.toByteArray()).substring(0, 12);
    }

    /** The first 12 hex characters of the hash over the sorted fixture paths and bytes. */
    public String setVersion() {
        return setVersion;
    }

    public List<Fixture> all() {
        return List.copyOf(fixtures);
    }

    /**
     * The fixture turn for a request, or empty (unseen input). A fixture whose stored request hash is not the current
     * request's counts as unseen: replaying it would show an answer to another question.
     */
    public Optional<Match> find(AiUseCase useCase, String scenarioKey, int turn, String promptVersion,
            String requestSha256, boolean preferRecorded) {
        Match best = null;
        for (Fixture fixture : fixtures) {
            if (!fixture.useCase().equals(useCase.id()) || !fixture.scenarioKey().equals(scenarioKey)) {
                continue;
            }
            Fixture.Turn answer = fixture.turn(turn);
            if (answer == null) {
                continue;
            }
            if (!promptVersion.equals(fixture.promptVersion()) || !requestSha256.equals(answer.requestSha256())) {
                log.warn("Stale {} fixture {}/{} turn {}: built for prompt {} and request {}, now prompt {} and "
                                + "request {}; the offline baseline answers", fixture.provenance(), useCase.id(),
                        scenarioKey, turn, fixture.promptVersion(), answer.requestSha256(), promptVersion,
                        requestSha256);
                continue;
            }
            if (best == null || fixture.recorded() == preferRecorded) {
                best = new Match(fixture, answer);
            }
        }
        return Optional.ofNullable(best);
    }

    /** The recording date of a scenario, for the badge of a listed call. */
    public Optional<String> recordedOn(String useCase, String scenarioKey, String promptVersion) {
        return fixtures.stream().filter(f -> f.recorded() && f.useCase().equals(useCase)
                        && f.scenarioKey().equals(scenarioKey) && f.promptVersion().equals(promptVersion))
                .map(f -> f.recordedWith().date()).findFirst();
    }

    private static Fixture parse(JsonMapper json, String path, byte[] bytes) {
        Fixture fixture;
        try {
            fixture = json.readValue(bytes, Fixture.class);
            AiUseCase.ofId(fixture.useCase());
        } catch (JacksonException | IllegalArgumentException e) {
            throw new IllegalStateException("AI fixture " + path + " is not valid: " + e.getMessage(), e);
        }
        String folder = path.substring(0, path.indexOf('/'));
        boolean recorded = fixture.recorded();
        if (!folder.equals(fixture.useCase()) || fixture.scenarioKey() == null || fixture.promptVersion() == null
                || !(recorded || "authored".equals(fixture.provenance()))
                || recorded && (fixture.recordedWith() == null || fixture.recordedWith().model() == null)
                || !recorded && (fixture.recordedWith() != null || fixture.authoredBy() == null)
                || fixture.turns() == null || fixture.turns().isEmpty()
                || !recorded && fixture.turns().stream().anyMatch(t -> t.usage() != null)) {
            throw new IllegalStateException("AI fixture " + path + " is not valid: it needs its folder's useCase, "
                    + "scenarioKey, promptVersion, provenance (authored with authoredBy and no usage, or recorded with "
                    + "recordedWith) and turns.");
        }
        return fixture;
    }

    private static Map<String, byte[]> load() {
        Map<String, byte[]> files = new TreeMap<>();
        try {
            for (Resource resource : new PathMatchingResourcePatternResolver()
                    .getResources("classpath*:ai-fixtures/*/*.json")) {
                String url = resource.getURL().toString();
                files.put(url.substring(url.lastIndexOf("ai-fixtures/") + "ai-fixtures/".length()),
                        resource.getContentAsByteArray());
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return files;
    }
}
