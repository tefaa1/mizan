package app.mizan.ai.eval;

import java.util.Map;
import java.util.LinkedHashMap;

/** A rate k/n with its 95% bounds (r3.md 6.2): Wilson, or the rule of three (upper bound 3/n) when k is 0. */
public record Wilson(int k, int n, double lower, double upper, String method) {

    private static final double Z = 1.96;

    public static Wilson of(int k, int n) {
        if (n <= 0 || k < 0 || k > n) {
            throw new IllegalArgumentException("not a rate: " + k + "/" + n);
        }
        if (k == 0) {
            return new Wilson(0, n, 0, Math.min(1, 3.0 / n), "rule-of-three");
        }
        double p = (double) k / n;
        double z2 = Z * Z;
        double centre = (p + z2 / (2 * n)) / (1 + z2 / n);
        double half = Z / (1 + z2 / n) * Math.sqrt(p * (1 - p) / n + z2 / (4.0 * n * n));
        return new Wilson(k, n, Math.max(0, centre - half), Math.min(1, centre + half), "wilson");
    }

    /** The metric as the result artifact stores it. */
    public Map<String, Object> toJson() {
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("k", k);
        json.put("n", n);
        if (k == 0) {
            json.put("method", method);
            json.put("upper", upper);
        } else {
            json.put("wilson95", new double[] {lower, upper});
        }
        return json;
    }
}
