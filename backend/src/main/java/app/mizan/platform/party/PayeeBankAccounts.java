package app.mizan.platform.party;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Supplier and employee bank accounts with dual control and cooling-off (r2a 2.2, 7.4). A change is REQUESTED (back
 * office {@code vendors:manage} or the party's portal user), VERIFIED by a call-back to the vendor master's number
 * (BANK_ACCOUNT approval level 1, {@code bankaccounts:verify}), APPROVED by the owner with step-up (level 2), then
 * COOLING_OFF until the business date, when job {@code platform.bank-account-cooling-off} makes it ACTIVE and retires
 * the account it replaces. Maker, verifier and approver differ.
 */
public interface PayeeBankAccounts {

    /** origin PORTAL or BACKOFFICE; opens the BANK_ACCOUNT approval. 422 invalid_iban, 409 bank_change_pending. */
    BankAccountView propose(UUID partyId, NewBankAccount account, String origin, UUID letterDocumentId);

    /** {@code bankaccounts:approve}: a REQUESTED, VERIFIED or COOLING_OFF change becomes REJECTED. */
    BankAccountView stop(UUID partyId, UUID accountId, String reason, int expectedVersion);

    /** Seed builder: an ACTIVE account of origin OPENING (before go-live is POSTED). */
    BankAccountView importOpening(UUID partyId, NewBankAccount account, LocalDate activatedOn);

    List<BankAccountView> list(UUID partyId);

    Optional<BankAccountView> find(UUID accountId);

    /** The ACTIVE account of the party in the currency, with its IBAN (payment files). */
    Optional<PayeeAccount> active(UUID partyId, String currency);

    /** Activates every COOLING_OFF account due on {@code today}; returns how many. */
    int activateDue(LocalDate today);
}
