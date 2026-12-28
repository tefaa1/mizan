package app.mizan.ai.fixtures;

import app.mizan.ai.AiHashes;
import app.mizan.ai.AiRequest;
import app.mizan.ai.metering.Answer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Record profile (r3.md 3.5): writes {@code <scenarioKey>.recorded.json} from live answers. Never a key or a body. */
public final class FixtureRecorder {

    private final JsonMapper json;
    private final Path directory;
    private final String commit;

    public FixtureRecorder(JsonMapper json, Path directory, String commit) {
        if (!directory.isAbsolute()) {
            throw new IllegalStateException("app.ai.record-dir must be an absolute path.");
        }
        this.json = json;
        this.directory = directory;
        this.commit = commit;
    }

    public synchronized void record(AiRequest<?> request, Answer<?> answer, LocalDate today) {
        String useCase = request.context().useCase().id();
        Path file = directory.resolve(useCase).resolve(request.context().scenarioKey() + ".recorded.json");
        List<Fixture.Turn> turns = new ArrayList<>();
        try {
            if (request.context().turn() > 1 && Files.exists(file)) {
                turns.addAll(json.readValue(Files.readAllBytes(file), Fixture.class).turns());
                turns.removeIf(turn -> turn.turn() >= request.context().turn());
            }
            JsonNode output = answer.value() == null ? null : json.valueToTree(answer.value());
            turns.add(new Fixture.Turn(request.context().turn(), AiHashes.requestSha256(request.prompt()),
                    answer.stopReason(), answer.refusalCategory(), output, answer.usage()));
            turns.sort(Comparator.comparingInt(Fixture.Turn::turn));
            Fixture fixture = new Fixture(useCase, request.context().scenarioKey(), request.context().promptVersion(),
                    "recorded", null, new Fixture.RecordedWith(answer.answeredModel(),
                    request.effort().name().toLowerCase(Locale.ROOT), today.toString(), commit), turns, null);
            Files.createDirectories(file.getParent());
            Files.writeString(file, json.writerWithDefaultPrettyPrinter().writeValueAsString(fixture)
                    .replace("\r\n", "\n") + "\n");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
