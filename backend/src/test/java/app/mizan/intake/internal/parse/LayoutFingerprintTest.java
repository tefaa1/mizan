package app.mizan.intake.internal.parse;

import static org.assertj.core.api.Assertions.assertThat;

import app.mizan.intake.internal.read.RawFiles;
import app.mizan.intake.internal.template.TemplateManifest;
import org.junit.jupiter.api.Test;

/** The layout fingerprint (docs/spec/intake.md 6.9) over the generator's files. */
class LayoutFingerprintTest {

    static String fingerprint(String file) {
        return LayoutFingerprint.of(RawFiles.read(GoldenFiles.file(file))).fingerprint();
    }

    @Test
    void revisionsShareALayoutAndDifferentLayoutsDiffer() {
        assertThat(fingerprint("swift-statement-2026-10.csv")).isEqualTo(fingerprint("swift-statement-2026-10-rev2.csv"))
                .isNotEqualTo(fingerprint("swift-claim-response.csv"));
        assertThat(fingerprint("nile-statement-2026-11-01.xlsx")).isEqualTo(fingerprint("nile-statement-2026-11-08.xlsx"))
                .isNotEqualTo(fingerprint("nile-statement-2026-11-26.xlsx"));
        assertThat(fingerprint("shiphub-statement-2026-11-01.xlsx"))
                .isEqualTo(fingerprint("shiphub-statement-2026-11-22.xlsx"));
    }

    @Test
    void everySampleHasADistinctStableFingerprint() {
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (TemplateManifest manifest : GoldenFiles.manifests().values()) {
            String first = fingerprint(manifest.sampleFile());
            assertThat(first).matches("[0-9a-f]{64}").isEqualTo(fingerprint(manifest.sampleFile()));
            assertThat(seen.add(first)).as(manifest.name()).isTrue();
        }
    }

    @Test
    void nileNewLayoutHasATwoRowHeader() {
        LayoutFingerprint.Layout layout = LayoutFingerprint.of(RawFiles.read(
                GoldenFiles.file("nile-statement-2026-11-26.xlsx")));
        assertThat(layout.headerRow()).isEqualTo(1);
        assertThat(layout.twoRowHeader()).isTrue();
        assertThat(layout.signature()).startsWith(LayoutFingerprint.VERSION + "\nXLSX\n");
    }
}
