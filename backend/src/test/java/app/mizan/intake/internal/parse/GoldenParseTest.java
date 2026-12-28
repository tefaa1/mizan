package app.mizan.intake.internal.parse;

import static org.assertj.core.api.Assertions.assertThat;

import app.mizan.intake.ImportFileState;
import app.mizan.intake.OracleMethod;
import app.mizan.intake.internal.read.RawBook;
import app.mizan.intake.internal.read.RawFiles;
import app.mizan.intake.internal.template.TemplateManifest;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** Every generator layout parses with its shipped template and passes the oracle (docs/spec/intake.md 12). */
class GoldenParseTest {

    static Stream<Arguments> layouts() {
        return Stream.of(
                Arguments.of("swift-csv", "swift-statement-2026-10.csv", 172, OracleMethod.SUMMARY_TOTALS),
                Arguments.of("swift-csv", "swift-statement-2026-10-rev2.csv", 173, OracleMethod.SUMMARY_TOTALS),
                Arguments.of("nile-xlsx-v1", "nile-statement-2026-11-01.xlsx", -1, OracleMethod.SUMMARY_TOTALS),
                Arguments.of("nile-xlsx-v1", "nile-statement-2026-11-22.xlsx", -1, OracleMethod.SUMMARY_TOTALS),
                Arguments.of("nile-xlsx-v2", "nile-statement-2026-11-26.xlsx", -1, OracleMethod.SUMMARY_TOTALS),
                Arguments.of("shiphub-xlsx", "shiphub-statement-2026-11-01.xlsx", -1, null),
                Arguments.of("pcb-xlsx", "pcb-statement-2026-11.xlsx", -1, OracleMethod.SUMMARY_TOTALS),
                Arguments.of("dtb-mt940", "dtb-statement-2026-11.mt940", -1, OracleMethod.SUMMARY_TOTALS),
                Arguments.of("swift-claim-response-csv", "swift-claim-response.csv", 3, null),
                Arguments.of("golive-opening-tb", "opening-tb.csv", -1, OracleMethod.GOLIVE_TIE_OUT),
                Arguments.of("golive-pending-cod", "opening-items-swift-pending-cod.csv", -1, OracleMethod.GOLIVE_TIE_OUT),
                Arguments.of("golive-remittance-in-transit", "opening-items-swift-remittance-in-transit.csv", -1,
                        OracleMethod.GOLIVE_TIE_OUT),
                Arguments.of("golive-bank-balances", "opening-items-bank-balances.csv", -1, OracleMethod.GOLIVE_TIE_OUT));
    }

    @ParameterizedTest(name = "{0} reads {1}")
    @MethodSource("layouts")
    void everyKnownLayoutParsesAndPassesTheOracle(String template, String file, int lines, OracleMethod method) {
        TemplateManifest manifest = GoldenFiles.manifests().get(template);
        byte[] bytes = GoldenFiles.file(file);
        RawBook book = RawFiles.read(bytes);
        ParseResult result = TemplateParser.parse(manifest.dsl(), manifest.kind(), book, GoldenFiles.context(file));

        assertThat(result.errors()).as("row errors").isEmpty();
        assertThat(result.lines()).isNotEmpty();
        if (lines > 0) {
            assertThat(result.lines()).hasSize(lines);
        }
        Oracle.Result oracle = Oracle.evaluate(manifest.kind(), manifest.dsl(), result, Oracle.BankCredits.NONE,
                (date, days) -> date.plusDays(days + 4L));
        assertThat(oracle.outcome()).as(oracle.report().toString()).isNotEqualTo(ImportFileState.REJECTED);
        if (method != null) {
            assertThat(oracle.method()).as(oracle.report().toString()).isEqualTo(method);
        }
        assertThat(LineIdentity.lineKeys(result.canonicalLines())).doesNotHaveDuplicates();
        assertThat(result.values().statementRef()).isNotBlank();
        List<String> hashes = result.canonicalLines().stream()
                .map(line -> LineIdentity.lineHash(LineIdentity.payload(line))).toList();
        assertThat(hashes).hasSize(result.lines().size());
    }
}
