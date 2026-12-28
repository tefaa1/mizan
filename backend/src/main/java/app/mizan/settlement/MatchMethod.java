package app.mizan.settlement;

/** How a statement line found its shipment ({@code settlement.v_settlement_line.match_method}), tried in this order. */
public enum MatchMethod {

    /** The printed AWB equals a shipment's AWB of the statement provider. */
    EXACT_AWB,

    /** The canonical AWB (upper case, ASCII digits, no separators) equals a shipment's normalized AWB. */
    NORMALIZED_AWB,

    /** The order number (digits canonicalized, Arabic-Indic included) identifies exactly one shipment. */
    ORDER_NUMBER,

    /** No shipment, but a go-live open item {@code SHIPMENT:{awb}} exists for the AWB (parcels at cut-over). */
    OPEN_ITEM,

    /** Unmatched: raises UNKNOWN_SHIPMENT; its COD posts to {@code OVERPAY:{statementKey}}. */
    NONE,

    /** Payout, wallet and marketplace lines (r2c 4): the provider's transaction reference names the open item. */
    TRANSACTION_REF,

    /** Payout and marketplace lines (r2c 4): the statement or payout reference names the open item. */
    STATEMENT_REF
}
