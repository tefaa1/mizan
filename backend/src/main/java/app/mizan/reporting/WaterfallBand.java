package app.mizan.reporting;

/**
 * One band of the waterfall: a part of the total (a negative amount steps up). Keys: {@code exchanges},
 * {@code return-pickups}, {@code exchange-netting}, {@code fees}, {@code banked}, {@code recovered},
 * {@code written-off}, {@code unexplained}.
 */
public record WaterfallBand(String key, String label, long amountMinor) {

    public static final String EXCHANGES = "exchanges";
    public static final String RETURN_PICKUPS = "return-pickups";
    public static final String EXCHANGE_NETTING = "exchange-netting";
    public static final String FEES = "fees";
    public static final String BANKED = "banked";
    public static final String RECOVERED = "recovered";
    public static final String WRITTEN_OFF = "written-off";
    public static final String UNEXPLAINED = "unexplained";
}
