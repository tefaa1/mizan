package app.mizan.reporting;

/**
 * An age bucket in business days: {@code 0-7}, {@code 8-14}, {@code 15-30}, {@code 30-plus} ({@code toBd} null =
 * open-ended).
 */
public record AgingBucket(String key, String label, Integer fromBd, Integer toBd, long amountMinor, long count) {
}
