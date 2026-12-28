package app.mizan.bench;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class BenchMathTest {

    @Test
    void takesTheNearestRankPercentile() {
        assertThat(BenchMath.percentile(new double[] {5, 1, 4, 2, 3}, 95)).isEqualTo(5);
        assertThat(BenchMath.percentile(new double[] {5, 1, 4, 2, 3}, 50)).isEqualTo(3);
        assertThat(BenchMath.max(new double[] {1, 7, 3})).isEqualTo(7);
    }

    @Test
    void scoresForecastWeeksInBasisPoints() {
        BenchMath.Accuracy a = BenchMath.accuracy(List.of(new BenchMath.Week(10_000, 8_000, true),
                new BenchMath.Week(10_000, 11_000, false)));
        assertThat(a).isEqualTo(new BenchMath.Accuracy(1500, -500, 5000, 2));
    }

    @Test
    void hasNoWapeWithoutActualInflows() {
        BenchMath.Accuracy a = BenchMath.accuracy(List.of(new BenchMath.Week(0, 500, false)));
        assertThat(a).isEqualTo(new BenchMath.Accuracy(null, null, 0, 1));
        assertThat(BenchMath.accuracy(List.of()).coverageBp()).isNull();
    }
}
