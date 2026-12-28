package app.mizan.banking.web;

import app.mizan.banking.BankLineState;
import app.mizan.banking.internal.BankingReads;
import app.mizan.platform.entity.EntityContext;
import app.mizan.platform.web.CursorPage;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Bank lines and the candidate finder of the matching workbench (screen 11). */
@RestController
@Tag(name = BankingApi.TAG, description = BankingApi.TAG_DESCRIPTION)
public class BankLineController {

    private final EntityContext entity;
    private final BankingReads reads;

    public BankLineController(EntityContext entity, BankingReads reads) {
        this.entity = entity;
        this.reads = reads;
    }

    @GetMapping("/api/bank-lines")
    @PreAuthorize("hasAuthority('banking:read')")
    @Operation(summary = "List bank lines of the current entity (keyset pagination by value date, then id)",
            description = """
                    Filters: moneyAccountId, state (repeatable), statementId, valueDateFrom/valueDateTo (inclusive), \
                    amountMinor (matches the absolute amount) and q (normalized narration or reference contains, or \
                    trigram word similarity >= 0.5); leftover=true keeps the lines the deterministic pipeline could \
                    not settle (UNMATCHED, or held by an ambiguous RULE proposal). Each line carries its live group summary and matchGroupId. \
                    nextCursor is opaque; null on the last page. 400 invalid_cursor for a cursor this endpoint did \
                    not issue.""")
    public CursorPage<BankLineDto> list(
            @RequestParam(name = "moneyAccountId", required = false) UUID moneyAccountId,
            @RequestParam(name = "state", required = false) List<BankLineState> states,
            @RequestParam(name = "statementId", required = false) UUID statementId,
            @RequestParam(name = "valueDateFrom", required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate valueDateFrom,
            @RequestParam(name = "valueDateTo", required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate valueDateTo,
            @RequestParam(name = "amountMinor", required = false) Long amountMinor,
            @RequestParam(name = "q", required = false) @Size(max = 100) String q,
            @RequestParam(name = "leftover", defaultValue = "false") boolean leftover,
            @RequestParam(name = "cursor", required = false) @Size(max = 200) String cursor,
            @RequestParam(name = "limit", defaultValue = "50") @Min(1) @Max(200) int limit) {
        return reads.bankLines(entity.requireEntityId(), new BankingReads.LineFilter(moneyAccountId, states,
                statementId, valueDateFrom, valueDateTo, amountMinor, q, leftover), cursor, limit);
    }

    @GetMapping("/api/bank-lines/{id}/candidates")
    @PreAuthorize("hasAuthority('banking:read')")
    @Operation(summary = "Rank open items that could clear a bank line (candidate finder), with the engine's suggestions",
            description = """
                    Candidates: open items of REMITTANCE_IN_TRANSIT and PROVIDER_PAYABLE with money left on the \
                    line's side, ranked by 0.5 * amount closeness + 0.3 / (1 + business days) + 0.2 * pg_trgm word \
                    similarity of the party's names to the narration (higher first). Suggestions: the engine's \
                    strategies as a dry run (UNMATCHED lines). Deterministic: the same data gives the same ranking. \
                    404 for an unknown line; 409 bank_line_not_unmatched when the line is neither UNMATCHED nor \
                    held by an ambiguous group.""")
    public MatchCandidatesResponse candidates(
            @PathVariable("id") UUID id,
            @RequestParam(name = "limit", defaultValue = "20") @Min(1) @Max(100) int limit,
            @RequestParam(name = "includeSuggestions", defaultValue = "true") boolean includeSuggestions) {
        return reads.candidates(entity.requireEntityId(), id, limit, includeSuggestions);
    }
}
