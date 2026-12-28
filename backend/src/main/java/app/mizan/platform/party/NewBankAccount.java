package app.mizan.platform.party;

/** The PROPOSE body of a bank-detail change (r2a 6.3 P3, 6.4 Q5 BANK_ACCOUNT). */
public record NewBankAccount(String currency, String bankName, String bic, String accountHolderName, String iban) {
}
