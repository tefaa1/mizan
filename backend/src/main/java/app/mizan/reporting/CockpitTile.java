package app.mizan.reporting;

/**
 * One cockpit tile: an amount (minor units of {@code currency}), a count, or both.
 *
 * @param hint one line of context ("within 5 business days")
 */
public record CockpitTile(String key, String label, Long amountMinor, Long count, String currency, String hint) {

    public static final String CASH_AT_BANKS = "cash-at-banks";
    public static final String CASH_AT_COURIERS = "cash-at-couriers";
    public static final String IN_TRANSIT = "in-transit";
    public static final String UNEXPLAINED_COD_GAP = "unexplained-cod-gap";
    public static final String CLAIMS_EXPIRING = "claims-expiring";
    public static final String PENDING_APPROVALS = "pending-approvals";
    public static final String RECOVERED_THIS_MONTH = "recovered-this-month";
}
