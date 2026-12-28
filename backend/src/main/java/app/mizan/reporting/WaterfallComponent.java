package app.mizan.reporting;

/**
 * What the waterfall's total is made of (not a band): {@code brought-forward}, {@code opening}, {@code collected},
 * {@code exchanges}, {@code return-pickups}.
 */
public record WaterfallComponent(String key, String label, long amountMinor) {
}
