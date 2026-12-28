package app.mizan.disputes;

/**
 * What a recovery allocation or a write-off moves in the ledger ({@code disputes.exception_item.component}), member
 * {@code component} of {@link ClaimRecovered.Allocation} and {@link WriteOffApproved} (SPEC 4.3).
 */
public enum RecoveryComponent {

    /** Cash collected by the courier: Cr CASH_AT_COURIER [{@code SHIPMENT:{awb}}]. */
    COD,

    /** Courier fees: Cr COURIER_FEES (net) and INPUT_VAT_PENDING (VAT); {@code feeType} names the fee. */
    FEE,

    /**
     * The goods of a lost parcel (LOST_PARCEL, which has no Cash-at-courier item before delivery). Not in SPEC 4.3's
     * COD/FEE list: the posting rules need a GOODS rule before LOST_PARCEL recoveries or write-offs can post
     * (docs/spec/disputes.md, open items).
     */
    GOODS
}
