package app.mizan.intake.internal.parse;

import static org.assertj.core.api.Assertions.assertThat;

import app.mizan.intake.ImportFileState;
import app.mizan.intake.OracleMethod;
import app.mizan.intake.StatementKind;
import app.mizan.intake.internal.read.RawFiles;
import app.mizan.intake.internal.template.TemplateManifest;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The oracle tiers (docs/spec/intake.md section 5) on the generator's Swift statement. */
public class OracleTest {

    static final String SWIFT = "swift-statement-2026-10.csv";
    static final Oracle.Calendar CALENDAR = (date, days) -> date.plusDays(days + 4L);

    /** The Swift October CSV with its footer's net total changed by {@code delta} (and optionally a row's net). */
    public static byte[] tamperedSwift(String deltaNet, boolean tamperRow) {
        String text = new String(GoldenFiles.file(SWIFT), StandardCharsets.UTF_8);
        String[] lines = text.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            if (lines[i].startsWith("TOTAL")) {
                lines[i] = bumpLast(lines[i], deltaNet);
            }
        }
        if (tamperRow) {
            for (int i = 1; i < 30 && i < lines.length; i++) {
                lines[i] = bumpLast(lines[i], "1.00");
            }
        }
        return String.join("\n", lines).getBytes(StandardCharsets.UTF_8);
    }

    static String bumpLast(String line, String delta) {
        boolean cr = line.endsWith("\r");
        String body = cr ? line.substring(0, line.length() - 1) : line;
        int comma = body.lastIndexOf(',');
        BigDecimal value = new BigDecimal(body.substring(comma + 1).strip()).add(new BigDecimal(delta));
        return body.substring(0, comma + 1) + value.toPlainString() + (cr ? "\r" : "");
    }

    static Oracle.Result evaluate(byte[] bytes, Oracle.BankCredits credits) {
        TemplateManifest swift = GoldenFiles.manifests().get("swift-csv");
        ParseResult parse = TemplateParser.parse(swift.dsl(), StatementKind.REMITTANCE, RawFiles.read(bytes),
                GoldenFiles.context(SWIFT));
        assertThat(parse.errors()).isEmpty();
        return Oracle.evaluate(StatementKind.REMITTANCE, swift.dsl(), parse, credits, CALENDAR);
    }

    @Test
    void swiftOctoberPassesTheFooterTotals() {
        Oracle.Result result = evaluate(GoldenFiles.file(SWIFT), Oracle.BankCredits.NONE);
        assertThat(result.method()).isEqualTo(OracleMethod.SUMMARY_TOTALS);
        assertThat(result.computed().get(app.mizan.intake.internal.template.DeclaredTotal.NET_TOTAL))
                .isEqualTo(7_580_097L);
    }

    @Test
    void aTamperedFooterFallsToRowIdentity() {
        Oracle.Result result = evaluate(tamperedSwift("10.00", false), Oracle.BankCredits.NONE);
        assertThat(result.outcome()).isEqualTo(ImportFileState.UNVERIFIED);
        assertThat(result.method()).isEqualTo(OracleMethod.ROW_IDENTITY);
        assertThat(result.report().identityRowsFailed()).isZero();
    }

    @Test
    void oneMatchingBankCreditVerifiesAndTwoAreAmbiguous() {
        UUID credit = UUID.randomUUID();
        Oracle.Result one = evaluate(tamperedSwift("10.00", false), (currency, amount, from, to) -> List.of(credit));
        assertThat(one.method()).isEqualTo(OracleMethod.BANK_CREDIT_AND_COUNT);
        assertThat(one.bankLineId()).isEqualTo(credit);
        Oracle.Result two = evaluate(tamperedSwift("10.00", false),
                (currency, amount, from, to) -> List.of(credit, UUID.randomUUID()));
        assertThat(two.method()).isEqualTo(OracleMethod.ROW_IDENTITY);
        assertThat(two.report().tiers().get(1).applicable()).isFalse();
    }

    @Test
    void tamperedRowsAndFooterFailTheOracle() {
        Oracle.Result result = evaluate(tamperedSwift("10.00", true), Oracle.BankCredits.NONE);
        assertThat(result.outcome()).isEqualTo(ImportFileState.REJECTED);
        assertThat(result.method()).isNull();
    }
}
