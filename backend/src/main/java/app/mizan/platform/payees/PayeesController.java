package app.mizan.platform.payees;

import app.mizan.platform.documents.DocumentKind;
import app.mizan.platform.documents.Documents;
import app.mizan.platform.documents.NewDocument;
import app.mizan.platform.party.NewBankAccount;
import app.mizan.platform.party.PayeeBankAccounts;
import app.mizan.platform.security.SessionUser;
import app.mizan.platform.web.DomainException;
import app.mizan.platform.web.Problems;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * Vendor and employee master data and payee bank accounts (r2a 6.3; r2-integration 7.1 platform #2, #3), and the
 * R1 list {@code GET /api/parties} with {@code include=bankAccounts}.
 */
@RestController
@Tag(name = "Parties", description = "Counterparties of the tenant")
public class PayeesController {

    static final long MAX_PART_BYTES = 10L * 1024 * 1024;

    private final PartyService parties;
    private final PayeeBankAccounts bankAccounts;
    private final Documents documents;

    PayeesController(PartyService parties, PayeeBankAccounts bankAccounts, Documents documents) {
        this.parties = parties;
        this.bankAccounts = bankAccounts;
        this.documents = documents;
    }

    @GetMapping("/api/parties")
    @Operation(summary = "List the parties, by code", description = "kind: PROVIDER, SUPPLIER, EMPLOYEE, "
            + "TAX_AUTHORITY, BANK or CUSTOMER_GROUP; all kinds when absent. include=bankAccounts adds the payee "
            + "bank accounts of suppliers and employees (never the IBAN).")
    public app.mizan.platform.web.PageResponse<PartyDetail> list(
            @RequestParam(name = "kind", required = false) String kind,
            @RequestParam(name = "include", required = false) String include) {
        List<PartyDetail> list = parties.list(kind == null || kind.isBlank() ? null : kind.strip(),
                include != null && include.contains("bankAccounts"));
        return app.mizan.platform.web.PageResponse.of(list, 0, Math.max(1, list.size()), list.size());
    }

    @PutMapping("/api/parties/{id}")
    @PreAuthorize("hasAuthority('vendors:manage')")
    @Operation(summary = "Create (If-None-Match: *) or update (If-Match) a party",
            description = "SUPPLIER or EMPLOYEE parties. 409 party_code_taken, 409 tax_id_taken, 412 stale_version.")
    public ResponseEntity<PartyDetail> upsert(
            @PathVariable("id") UUID id,
            @RequestHeader(name = "If-Match", required = false) String ifMatch,
            @RequestHeader(name = "If-None-Match", required = false) String ifNoneMatch,
            @RequestBody PartyUpsertRequest request) {
        boolean create = "*".equals(ifNoneMatch == null ? null : ifNoneMatch.strip());
        PartyDetail party = parties.upsert(id, ifMatch, ifNoneMatch, request);
        return ResponseEntity.status(create ? HttpStatus.CREATED : HttpStatus.OK)
                .header(HttpHeaders.ETAG, Problems.etag(party.version())).body(party);
    }

    @PostMapping(path = "/api/parties/{id}/bank-accounts", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAnyAuthority('vendors:manage', 'bankaccounts:approve')")
    @Operation(summary = "Propose or stop a payee bank account change (multipart: command and the bank letter)",
            description = "PROPOSE (vendors:manage): 201, opens the BANK_ACCOUNT approval (VERIFY call-back, then the "
                    + "owner with step-up); 422 invalid_iban, 409 bank_change_pending. STOP (bankaccounts:approve, "
                    + "If-Match: the account version): REQUESTED, VERIFIED or COOLING_OFF -> REJECTED.")
    public ResponseEntity<BankAccountDto> bankAccount(
            @PathVariable("id") UUID id,
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestHeader(name = "If-Match", required = false) String ifMatch,
            @RequestPart("command") BankAccountCommand command,
            @RequestPart(name = "letter", required = false) MultipartFile letter) {
        String op = command.op() == null ? "" : command.op().strip().toUpperCase(Locale.ROOT);
        SessionUser user = SessionUser.require();
        switch (op) {
            case "PROPOSE" -> {
                if (!user.hasPermission("vendors:manage")) {
                    throw DomainException.forbidden("missing_permission", "Proposing bank details needs vendors:manage.");
                }
                UUID letterId = storeLetter(id, letter);
                return ResponseEntity.status(HttpStatus.CREATED).body(BankAccountDto.of(bankAccounts.propose(id,
                        new NewBankAccount(command.currency(), command.bankName(), command.bic(),
                                command.accountHolderName(), command.iban()), "BACKOFFICE", letterId)));
            }
            case "STOP" -> {
                if (!user.hasPermission("bankaccounts:approve")) {
                    throw DomainException.forbidden("missing_permission", "Stopping a change needs bankaccounts:approve.");
                }
                if (command.accountId() == null) {
                    throw DomainException.badRequest("validation_failed", "accountId is required.");
                }
                return ResponseEntity.ok(BankAccountDto.of(bankAccounts.stop(id, command.accountId(), command.reason(),
                        Problems.ifMatchVersion(ifMatch))));
            }
            default -> throw DomainException.badRequest("invalid_op", "op is PROPOSE or STOP.");
        }
    }

    private UUID storeLetter(UUID partyId, MultipartFile letter) {
        if (letter == null || letter.isEmpty()) {
            return null;
        }
        if (letter.getSize() > MAX_PART_BYTES) {
            throw new DomainException("document_too_large", "A part is larger than 10 MB.", HttpStatus.CONTENT_TOO_LARGE);
        }
        try {
            return documents.store(new NewDocument(null, DocumentKind.INVOICE, "party", partyId, null,
                    letter.getOriginalFilename() == null ? "bank-letter" : letter.getOriginalFilename(),
                    letter.getContentType() == null ? MediaType.APPLICATION_OCTET_STREAM_VALUE : letter.getContentType(),
                    null, partyId), letter.getBytes()).id();
        } catch (IOException e) {
            throw DomainException.badRequest("unreadable_part", "The letter could not be read.");
        }
    }
}
