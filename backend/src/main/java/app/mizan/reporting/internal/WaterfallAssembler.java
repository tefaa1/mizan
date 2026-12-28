package app.mizan.reporting.internal;

import app.mizan.reporting.WaterfallBand;
import app.mizan.reporting.WaterfallComponent;
import app.mizan.reporting.WaterfallReport;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Turns the rows of {@code reporting.fn_waterfall} (sort, key, kind, amount) into a {@link WaterfallReport}: labels,
 * band order (as the SQL sorts them) and the balance flag. No arithmetic on amounts besides the balance check: the
 * bands are the SQL's.
 */
public final class WaterfallAssembler {

    /** A row of {@code reporting.fn_waterfall}. */
    public record Row(int sort, String key, String kind, long amountMinor) {
    }

    static final String TOTAL_LABEL = "COD due";

    private static final Map<String, String> BAND_LABELS = Map.of(
            WaterfallBand.EXCHANGES, "Exchanges (net COD)",
            WaterfallBand.RETURN_PICKUPS, "Return pickups refunded by couriers",
            WaterfallBand.EXCHANGE_NETTING, "Exchanges and return pickups settled in remittances",
            WaterfallBand.FEES, "Courier fees and deductions",
            WaterfallBand.BANKED, "Banked",
            WaterfallBand.RECOVERED, "Recovered on claims",
            WaterfallBand.WRITTEN_OFF, "Written off",
            WaterfallBand.UNEXPLAINED, "Unexplained");

    private static final Map<String, String> COMPONENT_LABELS = Map.of(
            "brought-forward", "Unexplained brought forward",
            "opening", "Opening balances at go-live",
            "collected", "COD delivered",
            "exchanges", "Exchanges",
            "return-pickups", "Return pickups");

    private WaterfallAssembler() {
    }

    public static WaterfallReport assemble(String period, LocalDate from, LocalDate to, String currency, List<Row> rows) {
        long total = 0;
        long remitted = 0;
        long inTransit = 0;
        List<WaterfallBand> bands = new ArrayList<>();
        List<WaterfallComponent> components = new ArrayList<>();
        for (Row row : rows.stream().sorted(java.util.Comparator.comparingInt(Row::sort)).toList()) {
            switch (row.kind()) {
                case "TOTAL" -> total = row.amountMinor();
                case "BAND" -> bands.add(new WaterfallBand(row.key(), BAND_LABELS.getOrDefault(row.key(), row.key()),
                        row.amountMinor()));
                case "COMPONENT" -> components.add(new WaterfallComponent(row.key(),
                        COMPONENT_LABELS.getOrDefault(row.key(), row.key()), row.amountMinor()));
                case "INFO" -> {
                    if (row.key().equals("remitted")) {
                        remitted = row.amountMinor();
                    } else if (row.key().equals("in-transit")) {
                        inTransit = row.amountMinor();
                    }
                }
                default -> throw new IllegalStateException("Unknown waterfall row kind " + row.kind());
            }
        }
        long sum = bands.stream().mapToLong(WaterfallBand::amountMinor).sum();
        return new WaterfallReport(period, from, to, currency, total, TOTAL_LABEL, bands, components, remitted,
                inTransit, sum == total);
    }
}
