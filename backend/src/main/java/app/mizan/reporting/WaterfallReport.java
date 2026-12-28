package app.mizan.reporting;

import java.time.LocalDate;
import java.util.List;

/**
 * {@code GET /api/reports/waterfall}: the COD money waterfall of a document-date window (docs/spec/reporting.md 3).
 * The bands sum to {@code totalMinor} (a tested invariant, also {@code reporting.v_waterfall_check}); the components
 * say what the total is made of and are not bands.
 *
 * @param period         the period code ("2026-11"), null for the to-date waterfall
 * @param from           first document date of the window, null = since the beginning
 * @param to             last document date of the window
 * @param totalMinor     COD due: brought forward + opening + collected + exchanges + return pickups
 * @param remittedMinor  the total net of fees (what the couriers owe after their deductions)
 * @param inTransitMinor the Remittance-in-transit balance at {@code to} (remitted, not yet banked)
 * @param balanced       the bands sum to the total
 */
public record WaterfallReport(String period, LocalDate from, LocalDate to, String currency, long totalMinor,
        String totalLabel, List<WaterfallBand> bands, List<WaterfallComponent> components, long remittedMinor,
        long inTransitMinor, boolean balanced) {

    public WaterfallReport {
        bands = List.copyOf(bands);
        components = List.copyOf(components);
    }

    /** The amount of the band with {@code key}, 0 when absent. */
    public long band(String key) {
        return bands.stream().filter(b -> b.key().equals(key)).mapToLong(WaterfallBand::amountMinor).sum();
    }
}
