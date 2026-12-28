package app.mizan.payables.internal;

import app.mizan.commerce.RefundPayees;
import app.mizan.platform.documents.DocumentKind;
import app.mizan.platform.documents.Documents;
import app.mizan.platform.documents.NewDocument;
import app.mizan.platform.money.BalanceGuards;
import app.mizan.platform.party.BankAccountView;
import app.mizan.platform.party.NewBankAccount;
import app.mizan.platform.party.PayeeAccount;
import app.mizan.platform.party.PayeeBankAccounts;
import app.mizan.platform.security.StepUp;
import app.mizan.platform.web.DomainException;
import java.io.IOException;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Binds {@link PlatformSeams} to the platform and commerce APIs (integrator: replaces the reflective binding). */
@Component
class DirectPlatformSeams implements PlatformSeams {

    private static final long MAX_PART_BYTES = 10L * 1024 * 1024;

    private final BalanceGuards guards;
    private final PayeeBankAccounts accounts;
    private final RefundPayees refundPayees;
    private final Documents documents;
    private final JsonMapper json;

    DirectPlatformSeams(BalanceGuards guards, PayeeBankAccounts accounts, RefundPayees refundPayees,
            Documents documents, JsonMapper json) {
        this.guards = guards;
        this.accounts = accounts;
        this.refundPayees = refundPayees;
        this.documents = documents;
        this.json = json;
    }

    @Override
    public void requireStepUp() {
        StepUp.require();
    }

    @Override
    public void moveCash(UUID entityId, String moneyAccountCode, long deltaMinor, String currency, String reference) {
        guards.move(entityId, "CASHBOX:" + moneyAccountCode, deltaMinor, currency, reference);
    }

    @Override
    public String decryptIban(UUID partyBankAccountId) {
        BankAccountView view = accounts.find(partyBankAccountId).orElseThrow(DirectPlatformSeams::inactive);
        PayeeAccount active = accounts.active(view.partyId(), view.currency())
                .filter(a -> a.id().equals(partyBankAccountId))
                .orElseThrow(DirectPlatformSeams::inactive);
        return active.iban();
    }

    @Override
    public RefundPayee refundPayee(UUID refundId) {
        RefundPayees.RefundPayee p = refundPayees.payee(refundId).orElseThrow(DirectPlatformSeams::inactive);
        return new RefundPayee(p.name(), p.account(), p.bic());
    }

    @Override
    public JsonNode proposeBankAccount(UUID partyId, JsonNode command, MultipartFile letter) {
        NewBankAccount account = json.convertValue(command, NewBankAccount.class);
        UUID letterId = null;
        if (letter != null && !letter.isEmpty()) {
            if (letter.getSize() > MAX_PART_BYTES) {
                throw new DomainException("document_too_large", "A part is larger than 10 MB.",
                        HttpStatus.CONTENT_TOO_LARGE);
            }
            try {
                letterId = documents.store(new NewDocument(null, DocumentKind.INVOICE, "party", partyId, null,
                        letter.getOriginalFilename() == null ? "bank-letter" : letter.getOriginalFilename(),
                        letter.getContentType() == null ? MediaType.APPLICATION_OCTET_STREAM_VALUE
                                : letter.getContentType(), null, partyId), letter.getBytes()).id();
            } catch (IOException e) {
                throw DomainException.badRequest("unreadable_part", "The letter could not be read.");
            }
        }
        return json.valueToTree(accounts.propose(partyId, account, "PORTAL", letterId));
    }

    private static DomainException inactive() {
        return new DomainException("bank_account_not_active", "The payee has no ACTIVE bank account.",
                HttpStatus.CONFLICT);
    }
}
