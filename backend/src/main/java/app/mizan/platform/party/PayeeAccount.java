package app.mizan.platform.party;

import java.util.UUID;

/** The ACTIVE payee account with its decrypted IBAN, for payment files only (r2a 5.3). */
public record PayeeAccount(UUID id, UUID partyId, String currency, String bankName, String bic, String holderName,
        String iban) {
}
