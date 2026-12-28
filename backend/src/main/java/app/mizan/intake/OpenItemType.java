package app.mizan.intake;

/**
 * What a go-live open item is (kind OPENING_ITEMS, PRODUCT 4.5); it is also the line's {@code line_type}
 * (docs/spec/ledger.md section 11.1). The ledger's go-live builds the open-item key from it and the line's fields
 * ({@code SHIPMENT:<awb>}, {@code REMIT:<provider>:<statementRef>}, {@code PROVIDER_AP:<provider>:<statementRef>}) unless
 * the line states its own {@link OpeningItemLine#openItemKey()}.
 */
public enum OpenItemType {
    /** Cash at courier: COD of a delivered parcel not yet remitted, per AWB. */
    PENDING_COD,
    /** A remittance statement issued before cut-over and paid after it. */
    REMITTANCE_IN_TRANSIT,
    /** An amount owed to a provider (negative statement net) at cut-over. */
    PROVIDER_PAYABLE,
    /** A bank account's balance at cut-over. */
    BANK_BALANCE;

    /** The {@code line_type} of an item of this type. */
    public LineType lineType() {
        return LineType.valueOf(name());
    }
}
