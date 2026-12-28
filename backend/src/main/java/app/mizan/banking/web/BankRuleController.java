package app.mizan.banking.web;

import app.mizan.banking.BankRuleState;
import app.mizan.banking.BankRuleView;
import app.mizan.banking.BankRules;
import app.mizan.banking.NewBankRule;
import app.mizan.banking.internal.BankingReads;
import app.mizan.platform.entity.EntityContext;
import app.mizan.platform.security.CurrentUser;
import app.mizan.platform.web.DomainException;
import app.mizan.platform.web.PageResponse;
import app.mizan.platform.web.Problems;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import java.net.URI;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Bank rules of the current entity (screen 12): versioned, activated by the finance manager, every activation audited. */
@RestController
@Tag(name = BankingApi.TAG, description = BankingApi.TAG_DESCRIPTION)
public class BankRuleController {

    private final EntityContext entity;
    private final CurrentUser user;
    private final BankRules rules;
    private final BankingReads reads;

    public BankRuleController(EntityContext entity, CurrentUser user, BankRules rules, BankingReads reads) {
        this.entity = entity;
        this.user = user;
        this.rules = rules;
        this.reads = reads;
    }

    @GetMapping("/api/bank-rules")
    @PreAuthorize("hasAuthority('banking:read')")
    @Operation(summary = "List bank rule versions (page is zero-based)",
            description = "Ordered by code, then version descending, each with its categorizedLines count. Filters: "
                    + "state, code.")
    public PageResponse<BankRuleDto> list(
            @RequestParam(name = "state", required = false) BankRuleState state,
            @RequestParam(name = "code", required = false) @Pattern(regexp = "^[A-Z0-9][A-Z0-9_-]{0,47}$") String code,
            @RequestParam(name = "page", defaultValue = "0") @Min(0) int page,
            @RequestParam(name = "size", defaultValue = "50") @Min(1) @Max(200) int size) {
        return reads.bankRules(entity.requireEntityId(), state, code, page, size);
    }

    @PostMapping("/api/bank-rules")
    @PreAuthorize("hasAuthority('bankrules:manage')")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Create a DRAFT bank rule, or a new DRAFT version of an existing code",
            description = """
                    A new code starts at version 1, an existing one gets the next version; narration tokens are \
                    normalized (ArabicText.normalizeForMatch) and deduplicated. 409 bank_rule_draft_exists (the code \
                    already has a DRAFT), 422 invalid_bank_rule (no condition, amount range reversed, \
                    transferReferencePrefix missing for OWN_TRANSFER or given for another category), 404 \
                    money_account_not_found. Answers 201 with Location and ETag.""")
    public ResponseEntity<BankRuleDto> create(@Valid @RequestBody CreateBankRuleRequest request) {
        boolean hasTokens = request.narrationAny() != null
                && request.narrationAny().stream().anyMatch(t -> t != null && !t.isBlank());
        boolean hasPrefix = request.referencePrefix() != null && !request.referencePrefix().isBlank();
        if (!hasTokens && !hasPrefix) {
            throw invalid("A bank rule needs a narration token or a reference prefix.");
        }
        boolean transfer = request.transferReferencePrefix() != null && !request.transferReferencePrefix().isBlank();
        if ((request.category() == app.mizan.banking.BankLineCategory.OWN_TRANSFER) != transfer) {
            throw invalid("transferReferencePrefix is required for OWN_TRANSFER and only there.");
        }
        BankRuleView created = rules.createVersion(new NewBankRule(entity.requireEntityId(), request.code(),
                request.name(), request.priority() == null ? 100 : request.priority(), request.moneyAccountId(),
                request.direction(), request.narrationAny(), hasPrefix ? request.referencePrefix().strip() : null,
                request.amountMinMinor(), request.amountMaxMinor(), request.category(),
                transfer ? request.transferReferencePrefix().strip() : null), user.userId());
        return ResponseEntity.created(URI.create("/api/bank-rules/" + created.id()))
                .eTag(Problems.etag(created.version()))
                .body(reads.ruleDto(created));
    }

    @PostMapping("/api/bank-rules/{id}/activate")
    @PreAuthorize("hasAuthority('bankrules:manage')")
    @Operation(summary = "Activate a DRAFT rule version; the code's ACTIVE version becomes SUPERSEDED",
            description = """
                    Audited bankrule.activated; clears the engine marker of the entity's UNMATCHED lines and enqueues \
                    auto-match for their accounts so they are categorized. 428 if_match_required, 412 stale_version, \
                    409 bank_rule_not_draft, 409 category_requires_finance_ops (SYSTEM_OF_RECORD in a BOOKS entity).""")
    public ResponseEntity<BankRuleDto> activate(
            @PathVariable("id") UUID id,
            @Parameter(description = BankingApi.IF_MATCH)
            @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch) {
        int version = Problems.ifMatchVersion(ifMatch);
        UUID entityId = entity.requireEntityId();
        reads.rule(entityId, id).orElseThrow(() -> DomainException.notFound("bank_rule", id));
        BankRuleView activated = rules.activate(id, version, user.userId());
        return ResponseEntity.ok().eTag(Problems.etag(activated.version())).body(reads.ruleDto(activated));
    }

    private static DomainException invalid(String message) {
        return new DomainException("invalid_bank_rule", message, HttpStatus.UNPROCESSABLE_ENTITY);
    }
}
