package app.mizan.payables.internal;

import java.util.UUID;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.databind.JsonNode;

/**
 * The platform APIs r2a 13.1 names but the contracts phase did not land ({@code platform.StepUp},
 * {@code platform.BalanceGuards}, {@code platform.parties.PartyBankAccounts}). Payables calls them only through this
 * seam; {@link DirectPlatformSeams} binds it to the platform and commerce APIs.
 */
public interface PlatformSeams {

    /** 403 {@code step_up_required} unless the session stepped up within 5 minutes (r2a 6.1). */
    void requireStepUp();

    /**
     * Moves a cash-box balance ({@code CASHBOX:{code}}) in the caller's transaction; 409 {@code insufficient_cash} when
     * the balance would go negative.
     */
    void moveCash(UUID entityId, String moneyAccountCode, long deltaMinor, String currency, String reference);

    /** The plain IBAN of an ACTIVE payee account, for a payment file (audited {@code bankaccount.decrypted}). */
    String decryptIban(UUID partyBankAccountId);

    /** Decrypted payee of a TRANSFER customer refund (commerce holds the ciphertext; {@code refunds:pay}). */
    RefundPayee refundPayee(UUID refundId);

    /** A refund payee in clear, for one payment file. */
    record RefundPayee(String name, String account, String bic) {
    }

    /** A portal bank-account request (Q5 BANK_ACCOUNT): the platform's PROPOSE with origin PORTAL. */
    JsonNode proposeBankAccount(UUID partyId, JsonNode command, MultipartFile letter);
}
