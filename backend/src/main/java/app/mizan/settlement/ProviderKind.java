package app.mizan.settlement;

/**
 * Kind of a provider contract ({@code settlement.provider_contract.kind}). R1 settles couriers and aggregators; R2 adds
 * OWN_RIDERS, PLATFORM_WALLET, MARKETPLACE and GATEWAY (additively, with the matching CHECK change).
 */
public enum ProviderKind {

    /** A courier that collects COD itself and remits it on its own statements. */
    COURIER,

    /**
     * An aggregator whose statement lines name the underlying carrier per AWB: fees are audited against that carrier's
     * contract, plus the aggregator's own per-parcel fee (fee type {@link FeeType#OTHER}).
     */
    AGGREGATOR,

    /** R2a: the merchant's own riders; manifests settle into a cash box (terms settleToMoneyAccountCode). */
    OWN_RIDERS,

    /** R2c: a platform wallet (Salla): COD and payment credits, fees and payouts. */
    PLATFORM_WALLET,

    /** R2c: a marketplace (Souqly): weekly statements with sales, fees and reserves. */
    MARKETPLACE,

    /** R2c: a card gateway or BNPL provider (Kemet Pay, Sahl): payouts of captures net of fees. */
    GATEWAY
}
