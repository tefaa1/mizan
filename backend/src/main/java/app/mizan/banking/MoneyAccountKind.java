package app.mizan.banking;

/** What a money account is ({@code banking.money_account.kind}). R1 imports statements of BANK accounts only. */
public enum MoneyAccountKind {
    /** A bank current account: statements arrive through intake (XLSX template, MT940). */
    BANK,
    /** A cash box or petty-cash float, reconciled against counts (R2). */
    CASH_BOX,
    /** A mobile or payment wallet (R2). */
    WALLET,
    /** A company card (R2). */
    CARD
}
