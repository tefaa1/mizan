package app.mizan.intake.ai;

import app.mizan.ai.AiHashes;
import app.mizan.intake.internal.parse.GoldenFiles;
import app.mizan.intake.internal.template.TemplateDslCodec;
import app.mizan.seed.generator.LayoutPack;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/**
 * Not a test: rewrites the few-shot examples, the authored fixtures and the hero files from {@link DevDrafts} after a
 * change of the prompt, the masking or the generator. Run it twice when the examples change, because they are part of
 * the prompt version: {@code ./mvnw test -Dtest=AuthorFixturesTest -Dauthor.fixtures=true}.
 */
@EnabledIfSystemProperty(named = "author.fixtures", matches = "true")
class AuthorFixturesTest {

    static final List<String> DEV = List.of("L01", "L02", "L03", "L04");
    static final List<String> FEW_SHOTS = List.of("L02", "L03");

    @Test
    void write() throws Exception {
        List<Map<String, Object>> shots = new ArrayList<>();
        for (String id : FEW_SHOTS) {
            DevDrafts.Case c = DevDrafts.dev(id);
            Map<String, Object> shot = new LinkedHashMap<>();
            shot.put("itemId", id);
            shot.put("input", c.masked().asInput("UNKNOWN"));
            shot.put("answer", DevDrafts.answers(c).getLast());
            shots.add(shot);
        }
        write(Path.of("src/main/resources/ai-prompts/template-draft/v1/fewshots.json"),
                TemplateDraftFixtures.JSON.writeValueAsString(shots));
        Files.createDirectories(TemplateDraftFixtures.DIRECTORY);
        for (String id : DEV) {
            DevDrafts.Case c = DevDrafts.dev(id);
            LayoutPack.Layout layout = c.layout();
            List<TemplateDraft> answers = DevDrafts.answers(c);
            TemplateDraftFixtures.Run run = TemplateDraftFixtures.run(layout, answers);
            write(TemplateDraftFixtures.path(layout), TemplateDraftFixtures.JSON.writerWithDefaultPrettyPrinter()
                    .writeValueAsString(TemplateDraftFixtures.document(layout, answers, run)));
            System.out.println(id + " " + run.outcome().outcomes() + " " + run.outcome().failure() + " "
                    + run.outcome().method());
            if (run.outcome().dsl() != null) {
                write(Path.of("target/template-draft-" + id + ".dsl.json"), TemplateDraftFixtures.JSON
                        .writeValueAsString(TemplateDslCodec.write(run.outcome().dsl())));
            }
        }
        LayoutPack.Layout hero = DevDrafts.dev(DevDrafts.HERO).layout();
        Map<String, Object> expected = new LinkedHashMap<>();
        expected.put("file", hero.fileName());
        expected.put("sha256", AiHashes.sha256(hero.bytes()));
        expected.put("canonicalLinesSha256", hero.truth().canonicalLinesSha256());
        expected.put("oracleMethod", hero.truth().oracleMethod());
        write(TemplateDraftFixtures.eval().resolve("hero.expected.json"),
                TemplateDraftFixtures.JSON.writerWithDefaultPrettyPrinter().writeValueAsString(expected));
        write(TemplateDraftFixtures.eval().resolve("hero.manual-dsl.json"), TemplateDraftFixtures.JSON
                .writerWithDefaultPrettyPrinter().writeValueAsString(TemplateDslCodec.write(
                        GoldenFiles.manifests().get("nile-xlsx-v2").dsl())));
    }

    private static void write(Path path, String text) throws Exception {
        Files.write(path, (text.replace("\r\n", "\n") + "\n").getBytes(StandardCharsets.UTF_8));
    }
}
