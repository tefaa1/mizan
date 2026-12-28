package app.mizan.intake.internal.parse;

import static org.assertj.core.api.Assertions.assertThat;

import app.mizan.intake.ImportFileState;
import app.mizan.intake.OracleMethod;
import app.mizan.intake.StatementKind;
import app.mizan.intake.internal.read.RawBook;
import app.mizan.intake.internal.read.RawFiles;
import app.mizan.intake.internal.template.TemplateManifest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/**
 * Spike c (tour step 6): Nile's new layout (two-row merged headers, Arabic-Indic digits, parentheses, a summary sheet)
 * fails the baseline and passes with the hand-written reference DSL. Writes target/artifacts/spike-c-hard-layout.json.
 */
@Tag("spike")
class NileHardLayoutSpikeTest {

    static final String FILE = "nile-statement-2026-11-26.xlsx";

    @Test
    void theBaselineFailsAndTheHandWrittenTemplatePasses() throws IOException {
        byte[] bytes = GoldenFiles.file(FILE);
        RawBook book = RawFiles.read(bytes);
        assertThat(Baseline.draft(book, LayoutFingerprint.of(book), StatementKind.REMITTANCE, FILE, null)).isEmpty();

        TemplateManifest v1 = GoldenFiles.manifests().get("nile-xlsx-v1");
        ParseResult withV1 = TemplateParser.parse(v1.dsl(), StatementKind.REMITTANCE, book, GoldenFiles.context(FILE));
        assertThat(withV1.errors()).isNotEmpty();

        TemplateManifest v2 = GoldenFiles.manifests().get("nile-xlsx-v2");
        long start = System.nanoTime();
        RawBook fresh = RawFiles.read(bytes);
        ParseResult parse = TemplateParser.parse(v2.dsl(), StatementKind.REMITTANCE, fresh, GoldenFiles.context(FILE));
        Oracle.Result oracle = Oracle.evaluate(StatementKind.REMITTANCE, v2.dsl(), parse, Oracle.BankCredits.NONE,
                (date, days) -> date.plusDays(days));
        long millis = (System.nanoTime() - start) / 1_000_000;

        assertThat(parse.errors()).isEmpty();
        assertThat(oracle.outcome()).isEqualTo(ImportFileState.VERIFIED);
        assertThat(oracle.method()).isEqualTo(OracleMethod.SUMMARY_TOTALS);

        Map<String, Object> artifact = new LinkedHashMap<>();
        artifact.put("spike", "c-hard-layout");
        artifact.put("file", FILE);
        artifact.put("baseline", "FAILED (two-row merged header needs the mapper)");
        artifact.put("rowsParsed", parse.lines().size());
        artifact.put("rowErrors", parse.errors().size());
        artifact.put("oracleOutcome", oracle.outcome().name());
        artifact.put("oracleMethod", oracle.method().name());
        artifact.put("oracleBadge", oracle.report().badge());
        artifact.put("ms", millis);
        artifact.put("date", LocalDate.now().toString());
        artifact.put("java.version", System.getProperty("java.version"));
        artifact.put("os.name", System.getProperty("os.name"));
        Path out = Path.of("target", "artifacts", "spike-c-hard-layout.json");
        Files.createDirectories(out.getParent());
        Files.writeString(out, JsonMapper.builder().build().writerWithDefaultPrettyPrinter()
                .writeValueAsString(artifact), StandardCharsets.UTF_8);
        assertThat(out).exists();
    }
}
