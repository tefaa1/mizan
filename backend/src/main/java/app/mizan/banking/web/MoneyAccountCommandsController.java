package app.mizan.banking.web;

import app.mizan.banking.BankLineCategory;
import app.mizan.banking.MoneyAccountDetails;
import app.mizan.banking.MoneyAccountKind;
import app.mizan.banking.MoneyAccountSetup;
import app.mizan.banking.MoneyAccountState;
import app.mizan.banking.MoneyAccounts;
import app.mizan.banking.internal.BankLineCodingService;
import app.mizan.platform.entity.EntityContext;
import app.mizan.platform.security.CurrentUser;
import app.mizan.platform.web.DomainException;
import app.mizan.platform.web.Idempotent;
import app.mizan.platform.web.Problems;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.json.JsonMapper;

/**
 * Money-account maintenance and bank-line coding (r2a 6.6 K1, K2).
 */
@RestController
@Tag(name = "Banking", description = "Money accounts, bank lines, matching and reconciliation")
public class MoneyAccountCommandsController {

    private final EntityContext entity;
    private final CurrentUser user;
    private final MoneyAccounts accounts;
    private final BankLineCodingService coding;
    private final JsonMapper json;

    public MoneyAccountCommandsController(EntityContext entity, CurrentUser user, MoneyAccounts accounts,
            BankLineCodingService coding, JsonMapper json) {
        this.entity = entity;
        this.user = user;
        this.accounts = accounts;
        this.coding = coding;
        this.json = json;
    }

    @PutMapping("/api/money-accounts/{id}")
    @PreAuthorize("hasAuthority('moneyaccounts:manage')")
    @Operation(summary = "Create, update or close a money account",
            description = "Create with If-None-Match: * (201), update or close (state CLOSED) with If-Match. A CASH_BOX "
                    + "needs custodianUserId and starts with its opening balance as cash; a CARD names the bank "
                    + "account that settles it. Audited moneyaccount.created / moneyaccount.updated.")
    public ResponseEntity<MoneyAccountDetail> upsert(
            @PathVariable("id") UUID id,
            @RequestHeader(name = "If-Match", required = false) String ifMatch,
            @RequestHeader(name = "If-None-Match", required = false) String ifNoneMatch,
            @RequestBody MoneyAccountUpsertRequest r) {
        boolean create = "*".equals(ifNoneMatch == null ? null : ifNoneMatch.strip());
        if (!create && ifMatch == null) {
            throw new DomainException("precondition_required", "Send If-None-Match: * to create or If-Match to update.",
                    HttpStatus.PRECONDITION_REQUIRED);
        }
        Integer version = create ? null : Problems.ifMatchVersion(ifMatch);
        MoneyAccountDetails d = accounts.upsert(id, new MoneyAccountSetup(entity.requireEntityId(), r.code(),
                r.kind() == null ? null : MoneyAccountKind.valueOf(r.kind()), r.name(), r.bankPartyId(), r.bankName(),
                r.currency(), r.accountRef(), r.ledgerAccountId(), r.openingBalanceMinor(), r.openingDate(), r.iban(), r.bic(),
                r.fileFormat(), r.paymentFloorMinor(), r.firstChequeNumber(), r.custodianUserId(),
                r.settledByMoneyAccountId(), r.state() == null ? null : MoneyAccountState.valueOf(r.state())),
                version, user.userId());
        MoneyAccountDetail body = detail(d);
        return ResponseEntity.status(create ? HttpStatus.CREATED : HttpStatus.OK)
                .eTag(Problems.etag(body.version())).body(body);
    }

    @PostMapping("/api/bank-lines/{id}/coding")
    @PreAuthorize("hasAuthority('banklines:code')")
    @Idempotent
    @Operation(summary = "Code an unmatched bank line to accounts or a card or cash transfer",
            description = "UNMATCHED lines of Books-mode entities only (409 mode_not_books). CODED: net + VAT of the "
                    + "lines equals the absolute line amount (422 coding_not_balanced). The line becomes CATEGORIZED "
                    + "and BankLineCategorized is submitted; audited bankline.coded.")
    public BankLineCodingResult code(
            @PathVariable("id") UUID id,
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestBody BankLineCodingRequest request) {
        BankLineCategory category = request.category() == null ? BankLineCategory.CODED
                : BankLineCategory.valueOf(request.category());
        List<BankLineCodingService.Line> lines = request.lines() == null ? List.of() : request.lines().stream()
                .map(l -> new BankLineCodingService.Line(l.accountId(), l.netMinor(), l.vatMinor(), l.taxCode(),
                        l.vatTreatment(), l.costCenter())).toList();
        UUID counter = category == BankLineCategory.CARD_SETTLEMENT ? request.cardMoneyAccountId()
                : request.cashMoneyAccountId();
        BankLineCodingService.Result r = coding.code(entity.requireEntityId(), id, category, lines, counter,
                request.partyId(), request.note(), user.userId());
        return new BankLineCodingResult(r.bankLineId(), "CATEGORIZED", r.category().name(),
                r.coding() == null ? null : json.valueToTree(r.coding()), r.businessEventId());
    }

    static MoneyAccountDetail detail(MoneyAccountDetails d) {
        var a = d.account();
        return new MoneyAccountDetail(a.id(), a.code(), a.kind().name(), a.name(), a.bankName(), a.currency(),
                a.ibanLast4(), d.iban(), d.bic(), d.fileFormat(), d.paymentFloorMinor(), d.firstChequeNumber(),
                d.custodianUserId(), d.settledByMoneyAccountId(), d.cashBalanceMinor(), a.ledgerAccountId(),
                a.state().name(), a.version());
    }
}
