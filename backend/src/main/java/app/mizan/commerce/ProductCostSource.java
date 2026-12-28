package app.mizan.commerce;

/** Where a standard unit cost comes from ({@code commerce.product_cost.source}). */
public enum ProductCostSource {

    /** The demo seed. */
    SEED,

    /** A SKU cost import. */
    IMPORT,

    /** Entered by a user. */
    MANUAL,

    /** Loaded with the go-live opening balances. */
    GO_LIVE
}
