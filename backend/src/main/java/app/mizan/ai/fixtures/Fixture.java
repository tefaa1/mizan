package app.mizan.ai.fixtures;

import app.mizan.ai.AiUsage;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.util.List;
import tools.jackson.databind.JsonNode;

/** A fixture file (r3.md 3.4): recorded or hand-authored answers of one scenario, per turn. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record Fixture(String useCase, String scenarioKey, String promptVersion, String provenance, String authoredBy,
                      RecordedWith recordedWith, List<Turn> turns, JsonNode expected) {

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record RecordedWith(String model, String effort, String date, String commit) {
    }

    /** {@code output} is the output record as JSON ({@code final} in the file); null for a refusal. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Turn(int turn, String requestSha256, String stopReason, String refusalCategory,
                       @com.fasterxml.jackson.annotation.JsonProperty("final") JsonNode output, AiUsage usage) {
    }

    public boolean recorded() {
        return "recorded".equals(provenance);
    }

    Turn turn(int number) {
        return turns.stream().filter(t -> t.turn() == number).findFirst().orElse(null);
    }
}
