package app.mizan.intake.internal.parse;

import static org.assertj.core.api.Assertions.assertThat;

import app.mizan.intake.AdjustmentKind;
import app.mizan.intake.CanonicalLine;
import app.mizan.intake.FeeType;
import app.mizan.intake.LineType;
import app.mizan.intake.RemittanceLine;
import app.mizan.intake.RemittanceStatus;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Line keys, canonical JSON and hashes (docs/spec/intake.md 8.6). */
class LineKeyAndHashTest {

    static RemittanceLine parcel(int lineNo, String awb, long cod, Map<FeeType, Long> fees) {
        long feeTotal = fees.values().stream().mapToLong(Long::longValue).sum();
        return new RemittanceLine(lineNo, LineType.PARCEL, awb, "SB-1", null, LocalDate.of(2026, 10, 3),
                RemittanceStatus.DELIVERED, null, "DELIVERED", "EGP", cod, fees, 0, cod - feeTotal, 1200, null, null,
                null, null, null);
    }

    @Test
    void keysPerTypeWithRepeats() {
        List<CanonicalLine> lines = List.of(parcel(1, "sw-403 205.33", 1000, Map.of()), parcel(2, "SW40320533", 500,
                Map.of()), parcel(3, "-", 500, Map.of()),
                new RemittanceLine(4, LineType.ADJUSTMENT, null, null, null, null, null, null, null, "EGP", 0, Map.of(),
                        0, -500, null, null, AdjustmentKind.CLAIM_RECOVERY, "CLM-7", null, null));
        assertThat(LineIdentity.lineKeys(lines)).containsExactly("AWB:SW40320533", "AWB:SW40320533#2",
                "ORDER:SB1", "ADJ:CLAIM_RECOVERY:CLM7");
        assertThat(LineIdentity.normalizeAwb("٤٠٣٢")).isEqualTo("4032");
        assertThat(LineIdentity.normalizeAwb(" - ")).isNull();
    }

    @Test
    void theHashIgnoresLineNumbersAndZeroFees() {
        RemittanceLine a = parcel(1, "SW1", 1000, Map.of(FeeType.DELIVERY, 100L));
        RemittanceLine b = parcel(7, "SW1", 1000, Map.of(FeeType.DELIVERY, 100L, FeeType.RETURN, 0L));
        assertThat(LineIdentity.lineHash(LineIdentity.payload(a))).isEqualTo(LineIdentity.lineHash(
                LineIdentity.payload(b)));
        String json = LineIdentity.canonicalJson(LineIdentity.payload(a));
        assertThat(json).doesNotContain("lineNo").doesNotContain("null").startsWith("{\"awb\":\"SW1\"");
        assertThat(LineIdentity.linesHash(List.of("b", "a"))).isEqualTo(LineIdentity.linesHash(List.of("a", "b")));
    }
}
