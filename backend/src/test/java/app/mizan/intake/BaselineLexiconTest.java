package app.mizan.intake;

import static org.assertj.core.api.Assertions.assertThat;

import app.mizan.intake.internal.template.CanonicalField;
import app.mizan.intake.internal.template.DeclaredTotal;
import app.mizan.intake.internal.template.StatementField;
import app.mizan.intake.internal.template.TemplateDsl;
import app.mizan.intake.internal.template.TemplateManifest;
import app.mizan.intake.internal.template.ValueSource;
import app.mizan.platform.text.ArabicText;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The deterministic baseline's lexicon ({@code intake/baseline/lexicon.json}, docs/spec/intake.md section 7): its
 * names are canonical, no header text means two things within a kind, it recognizes every clean R1 layout, and it does
 * not recognize Nile's new two-row layout (the tour maps that one by hand).
 */
class BaselineLexiconTest {

    static final JsonNode LEXICON = read("intake/baseline/lexicon.json");

    @Test
    void everyNameIsCanonicalAndNoHeaderIsAmbiguousWithinAKind() {
        for (Map.Entry<String, JsonNode> kindEntry : LEXICON.get("kinds").properties()) {
            StatementKind kind = StatementKind.valueOf(kindEntry.getKey());
            assertThat(kind.supportedInR1()).as(kind.name()).isTrue();
            JsonNode section = kindEntry.getValue();
            Map<String, String> owners = new HashMap<>();
            for (Map.Entry<String, JsonNode> field : section.get("fields").properties()) {
                assertThat(CanonicalField.valueOf(field.getKey()).appliesTo(kind)).as(field.getKey()).isTrue();
                claim(owners, kind, field.getKey(), field.getValue());
            }
            for (Map.Entry<String, JsonNode> column : section.get("statementColumns").properties()) {
                StatementField.valueOf(column.getKey());
                claim(owners, kind, "statement." + column.getKey(), column.getValue());
            }
            section.get("statementLabels").propertyNames().forEach(StatementField::valueOf);
            section.get("totalLabels").propertyNames().forEach(DeclaredTotal::valueOf);
        }
        for (Map.Entry<String, JsonNode> map : LEXICON.get("valueMaps").properties()) {
            CanonicalField.valueOf(map.getKey());
            Map<String, String> codes = new HashMap<>();
            map.getValue().properties().forEach(entry -> {
                String previous = codes.put(ArabicText.normalizeForMatch(entry.getKey()), entry.getValue().asString());
                assertThat(previous == null || previous.equals(entry.getValue().asString()))
                        .as(map.getKey() + " " + entry.getKey()).isTrue();
            });
        }
    }

    @Test
    void theBaselineRecognizesEveryCleanReleaseOneLayout() {
        for (String resource : TemplateManifest.R1_RESOURCES) {
            TemplateManifest manifest = TemplateDslTest.manifest(resource);
            TemplateDsl dsl = manifest.dsl();
            if (!manifest.seedInstalls() || dsl.header() == null) {
                continue;
            }
            JsonNode section = LEXICON.get("kinds").get(manifest.kind().name());
            for (TemplateDsl.ColumnBinding binding : dsl.columns()) {
                if (binding.header() == null) {
                    continue;
                }
                assertThat(synonyms(section.get("fields").get(binding.field().name())))
                        .as(resource + " " + binding.field())
                        .contains(ArabicText.normalizeForMatch(binding.header().getLast()));
            }
            dsl.statement().forEach((field, source) -> {
                if (source instanceof ValueSource.DataColumn column && column.header() != null) {
                    assertThat(synonyms(section.get("statementColumns").get(field.name())))
                            .as(resource + " statement " + field)
                            .contains(ArabicText.normalizeForMatch(column.header().getLast()));
                }
            });
            dsl.valueMaps().forEach((field, map) -> map.forEach((printed, code) ->
                    assertThat(valueCode(field, printed)).as(resource + " " + field + " " + printed)
                            .isEqualTo(code)));
        }
    }

    @Test
    void theBaselineDoesNotRecognizeNileNewLayout() {
        TemplateManifest nileNew = TemplateDslTest.manifest("intake/templates/nile-xlsx-v2.json");
        JsonNode fields = LEXICON.get("kinds").get("REMITTANCE").get("fields");
        Set<String> known = new java.util.HashSet<>();
        fields.properties().forEach(entry -> known.addAll(synonyms(entry.getValue())));
        List<String> unknown = new ArrayList<>();
        for (TemplateDsl.ColumnBinding binding : nileNew.dsl().columns()) {
            String child = ArabicText.normalizeForMatch(binding.header().getLast());
            if (!known.contains(child)) {
                unknown.add(binding.header().getLast());
            }
        }
        assertThat(unknown).as("second header row cells without a synonym").isNotEmpty();
        assertThat(nileNew.dsl().header().rowCount()).isEqualTo(2);
    }

    // --- helpers -----------------------------------------------------------------------------------------------------

    private static void claim(Map<String, String> owners, StatementKind kind, String owner, JsonNode texts) {
        assertThat(texts.isArray() && !texts.isEmpty()).as(kind + " " + owner).isTrue();
        for (JsonNode text : texts) {
            String previous = owners.put(ArabicText.normalizeForMatch(text.asString()), owner);
            assertThat(previous == null || previous.equals(owner))
                    .as(kind + ": '" + text.asString() + "' is a synonym of " + previous + " and " + owner).isTrue();
        }
    }

    private static Set<String> synonyms(JsonNode texts) {
        Set<String> set = new java.util.HashSet<>();
        if (texts != null) {
            texts.forEach(text -> set.add(ArabicText.normalizeForMatch(text.asString())));
        }
        return set;
    }

    /** The lexicon's code for a printed value, or null when the lexicon does not know it. */
    private static String valueCode(CanonicalField field, String printed) {
        JsonNode map = LEXICON.get("valueMaps").get(field.name());
        if (map == null) {
            return null;
        }
        String key = ArabicText.normalizeForMatch(printed);
        for (Map.Entry<String, JsonNode> entry : map.properties()) {
            if (ArabicText.normalizeForMatch(entry.getKey()).equals(key)) {
                return entry.getValue().asString();
            }
        }
        return null;
    }

    private static JsonNode read(String resource) {
        try (InputStream in = BaselineLexiconTest.class.getClassLoader().getResourceAsStream(resource)) {
            return JsonMapper.builder().build().readTree(in.readAllBytes());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
