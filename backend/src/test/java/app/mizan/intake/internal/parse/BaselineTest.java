package app.mizan.intake.internal.parse;

import static org.assertj.core.api.Assertions.assertThat;

import app.mizan.intake.StatementKind;
import app.mizan.intake.internal.read.RawBook;
import app.mizan.intake.internal.read.RawFiles;
import app.mizan.intake.internal.template.TemplateDsl;
import app.mizan.intake.internal.template.TemplateManifest;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** The deterministic baseline (docs/spec/intake.md section 7). */
class BaselineTest {

    static Optional<Baseline.Draft> draft(String file, StatementKind hint) {
        byte[] bytes = GoldenFiles.file(file);
        RawBook book = RawFiles.read(bytes);
        return Baseline.draft(book, LayoutFingerprint.of(book), hint, file,
                file.endsWith(".csv") ? Baseline.delimiter(bytes) : null);
    }

    static String linesHash(TemplateDsl dsl, StatementKind kind, String file) {
        ParseResult parse = TemplateParser.parse(dsl, kind, RawFiles.read(GoldenFiles.file(file)),
                GoldenFiles.context(file));
        assertThat(parse.errors()).as(file).isEmpty();
        List<String> hashes = parse.canonicalLines().stream()
                .map(line -> LineIdentity.lineHash(LineIdentity.payload(line))).toList();
        return LineIdentity.linesHash(hashes);
    }

    @Test
    void theSwiftBaselineReadsTheSameLinesAsTheSeedTemplate() {
        Baseline.Draft draft = draft("swift-statement-2026-10.csv", null).orElseThrow();
        assertThat(draft.kind()).isEqualTo(StatementKind.REMITTANCE);
        TemplateManifest seed = GoldenFiles.manifests().get("swift-csv");
        assertThat(linesHash(draft.dsl(), StatementKind.REMITTANCE, "swift-statement-2026-10.csv"))
                .isEqualTo(linesHash(seed.dsl(), StatementKind.REMITTANCE, "swift-statement-2026-10.csv"));
    }

    @Test
    void nileNewLayoutStopsAtTheTwoRowHeader() {
        assertThat(draft("nile-statement-2026-11-26.xlsx", null)).isEmpty();
        assertThat(draft("nile-statement-2026-11-26.xlsx", StatementKind.REMITTANCE)).isEmpty();
    }

    @Test
    void otherLayoutsAreClassifiedByKind() {
        assertThat(draft("swift-claim-response.csv", null)).map(Baseline.Draft::kind)
                .contains(StatementKind.COURIER_RESPONSE);
        assertThat(draft("opening-tb.csv", null)).map(Baseline.Draft::kind).contains(StatementKind.OPENING_TB);
        assertThat(draft("dtb-statement-2026-11.mt940", null)).map(Baseline.Draft::kind).contains(StatementKind.BANK);
    }
}
