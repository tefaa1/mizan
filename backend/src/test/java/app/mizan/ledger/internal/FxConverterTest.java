package app.mizan.ledger.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

/** Currency conversion (ADR-002, docs/spec/ledger.md 9.6). */
class FxConverterTest {

    @Test
    void convertsWithMinorUnitsAndHalfUp() {
        // USD 10.00 at 48.5025 EGP = 485.025 -> 485.03
        assertThat(FxConverter.convert(1_000, "USD", "EGP", new BigDecimal("48.5025"))).isEqualTo(48_503);
        // KWD 1.000 (3 digits) at 160.40 EGP = 160.40
        assertThat(FxConverter.convert(1_000, "KWD", "EGP", new BigDecimal("160.40"))).isEqualTo(16_040);
        // KWD 0.005 at 160.41 = 0.80205 -> 0.80
        assertThat(FxConverter.convert(5, "KWD", "EGP", new BigDecimal("160.41"))).isEqualTo(80);
        assertThat(FxConverter.convert(-1_000, "USD", "EGP", new BigDecimal("48.5025"))).isEqualTo(-48_503);
    }

    @Test
    void proRataKeepsTheRemainderOnTheSecondPart() {
        assertThat(FxConverter.proRata(48_503, 400, 1_000)).isEqualTo(19_401);
        assertThat(FxConverter.proRata(48_503, 1_000, 1_000)).isEqualTo(48_503);
        assertThat(FxConverter.proRata(48_503, 0, 1_000)).isZero();
    }
}
