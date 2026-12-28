package app.mizan.platform.party;

/** What a party is to the merchant ({@code party.kind}). Couriers and wallets are PROVIDER parties. */
public enum PartyKind {
    PROVIDER,
    SUPPLIER,
    EMPLOYEE,
    TAX_AUTHORITY,
    BANK,
    CUSTOMER_GROUP
}
