package app.mizan.intake.ai;

import static org.assertj.core.api.Assertions.assertThat;

import app.mizan.ai.AiHashes;
import app.mizan.ai.AiPrompt;
import app.mizan.ai.MaskTokens;
import app.mizan.ai.PiiDetector;
import app.mizan.intake.internal.template.CanonicalField;
import app.mizan.intake.internal.read.RawFiles;
import app.mizan.seed.generator.GeneratedWorld;
import app.mizan.seed.generator.GeneratorConfig;
import app.mizan.seed.generator.LayoutPack;
import app.mizan.seed.generator.WorldGenerator;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** What goes into the request (r3.md 3.4, 3.9, 6.1): no personal data, dev examples only, current fixtures. */
class TemplateDraftPromptTest {

    @Test
    void noLayoutLeaksACustomerAndNothingLooksPersonal() {
        List<String> secrets = new ArrayList<>();
        for (GeneratorConfig config : List.of(GeneratorConfig.defaults(), GeneratorConfig.heldOutDefaults())) {
            GeneratedWorld world = WorldGenerator.generate(config);
            world.customers().forEach(c -> secrets.addAll(Stream.of(c.name(), c.phone(), c.address1())
                    .filter(s -> s != null && !s.isBlank()).toList()));
        }
        for (LayoutPack.Layout layout : DevDrafts.layouts()) {
            AiPrompt prompt = TemplateDraftPrompts.first(DevDrafts.mask(layout), null);
            String all = prompt.system() + prompt.staticBlocks() + prompt.userContent();
            assertThat(secrets.stream().filter(all::contains).toList()).as(layout.id()).isEmpty();
            assertThat(new PiiDetector().scan(MaskTokens.strip(all))).as(layout.id()).isEmpty();
        }
    }

    @Test
    void businessCellsStayAndPersonalOnesBecomeTokens() {
        String csv = "كشف رقم,NE-20261101\nAWB,Consignee,Phone,Email,Cash\n"
                + "NE7204109141,منى السيد,01012345678,mona@example.com,\"1,250.00\"\n";
        String input = TemplateDraftFixtures.JSON.writeValueAsString(MaskedFile.of(
                RawFiles.read(csv.getBytes(StandardCharsets.UTF_8)), "statement.csv").asInput("UNKNOWN"));
        assertThat(input).contains("NE7204109141", "NE-20261101", "1,250.00", "Consignee")
                .doesNotContain("منى", "01012345678", "mona@");
    }

    /** A short second sheet with data is masked like the first; only headers, footers and key/value sheets are labels. */
    @Test
    void aSmallSheetWithDataIsNotAllLabels() throws Exception {
        List<List<String>> statement = new ArrayList<>(List.of(List.of("AWB", "Amount", "Date")));
        List<List<String>> returns = new ArrayList<>(List.of(List.of("AWB", "Consignee", "Address", "Amount")));
        for (int i = 0; i < 50; i++) {
            statement.add(List.of("NE720410" + (1000 + i), "1,250.00", "2026-11-0" + (i % 9 + 1)));
        }
        for (int i = 0; i < 20; i++) {
            returns.add(List.of("NE720411" + (1000 + i), "Mona Sayed " + i, i + " Tahrir St", "95.50"));
        }
        Map<String, List<List<String>>> sheets = new LinkedHashMap<>();
        sheets.put("Statement", statement);
        sheets.put("Returns", returns);
        sheets.put("Contacts", List.of(List.of("Consignee", "City", "Note"), List.of("Hany Fouad", "Giza", "call")));
        sheets.put("Summary", List.of(List.of("Total COD"), List.of("Courier fee", "95.50")));
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (XSSFWorkbook workbook = new XSSFWorkbook()) {
            sheets.forEach((name, rows) -> {
                var sheet = workbook.createSheet(name);
                for (int r = 0; r < rows.size(); r++) {
                    var row = sheet.createRow(r);
                    for (int c = 0; c < rows.get(r).size(); c++) {
                        row.createCell(c).setCellValue(rows.get(r).get(c));
                    }
                }
            });
            workbook.write(bytes);
        }
        String input = TemplateDraftFixtures.JSON.writeValueAsString(MaskedFile.of(
                RawFiles.read(bytes.toByteArray()), "statement.xlsx").asInput("UNKNOWN"));
        assertThat(input).contains("NE7204111000", "Consignee", "Address", "Courier fee", "Total COD")
                .doesNotContain("Mona", "Tahrir", "Hany");
    }

    @Test
    void theStaticPrefixIsTheSameForEveryFile() {
        assertThat(DevDrafts.layouts().stream().map(l -> AiHashes.prefixSha256(
                TemplateDraftPrompts.first(DevDrafts.mask(l), null))).distinct()).hasSize(1);
        assertThat(TemplateDraftPrompts.PROMPT_VERSION).startsWith("template-draft@1+sha:");
    }

    @Test
    void examplesComeFromTheDevSplitAndAreTheCurrentMaskedFiles() {
        JsonNode shots = TemplateDraftFixtures.JSON.readTree(TemplateDraftPrompts.FEWSHOTS);
        assertThat(shots).hasSize(AuthorFixturesTest.FEW_SHOTS.size());
        for (JsonNode shot : shots) {
            DevDrafts.Case c = DevDrafts.dev(shot.get("itemId").asString());
            assertThat(shot.get("input")).isEqualTo(TemplateDraftFixtures.JSON.readTree(
                    TemplateDraftFixtures.JSON.writeValueAsString(c.masked().asInput("UNKNOWN"))));
        }
    }

    @Test
    void theModelsVocabularyIsPartOfTheTemplateLanguage() {
        for (TemplateDraft.TargetField field : TemplateDraft.TargetField.values()) {
            if (field != TemplateDraft.TargetField.IGNORE) {
                assertThat(CanonicalField.valueOf(field.name())).isNotNull();
            }
        }
    }
}
