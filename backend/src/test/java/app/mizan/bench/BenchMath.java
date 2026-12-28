package app.mizan.bench;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Arrays;
import java.util.List;

/** The statistics of the bench harness: nearest-rank percentiles and the forecast accuracy of r3.md 8.5. */
final class BenchMath {

    /** One scored forecast week: actual inflow A, forecast P50 F, and whether P10 <= A <= P90. */
    record Week(long actualMinor, long forecastMinor, boolean withinBand) {
    }

    /** Basis points; WAPE and bias are null when there was no actual inflow to compare with. */
    record Accuracy(Integer wapeBp, Integer biasBp, Integer coverageBp, int n) {
    }

    private BenchMath() {
    }

    static double max(double[] values) {
        return Arrays.stream(values).max().orElseThrow();
    }

    static double percentile(double[] values, int p) {
        double[] sorted = values.clone();
        Arrays.sort(sorted);
        return sorted[Math.max(0, (int) Math.ceil(p / 100.0 * sorted.length) - 1)];
    }

    static Accuracy accuracy(List<Week> weeks) {
        long absError = 0;
        long error = 0;
        long absActual = 0;
        int within = 0;
        for (Week w : weeks) {
            absError += Math.abs(w.actualMinor() - w.forecastMinor());
            error += w.forecastMinor() - w.actualMinor();
            absActual += Math.abs(w.actualMinor());
            within += w.withinBand() ? 1 : 0;
        }
        return new Accuracy(basisPoints(absError, absActual), basisPoints(error, absActual),
                basisPoints(within, weeks.size()), weeks.size());
    }

    private static Integer basisPoints(long part, long whole) {
        return whole == 0 ? null : BigDecimal.valueOf(part).multiply(BigDecimal.valueOf(10_000))
                .divide(BigDecimal.valueOf(whole), 0, RoundingMode.HALF_UP).intValueExact();
    }
}
