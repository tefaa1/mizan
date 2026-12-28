package app.mizan.reporting;

/**
 * A row of {@code reporting.v_waterfall_check}: {@code checkId} {@code waterfall:to-date} or
 * {@code waterfall:<period code>}, {@code differenceMinor} = total minus the sum of the bands (0 = consistent).
 */
public record WaterfallCheck(String checkId, long differenceMinor) {
}
