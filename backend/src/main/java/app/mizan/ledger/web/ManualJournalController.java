package app.mizan.ledger.web;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * Manual journals through approval (r2b 6.1 L1).
 */
@RestController
@Tag(name = "Ledger", description = "Chart of accounts, periods, journals, open items, business events and go-live")
public class ManualJournalController {

    private final app.mizan.ledger.internal.ManualJournals journals;

    ManualJournalController(app.mizan.ledger.internal.ManualJournals journals) {
        this.journals = journals;
    }

    @PostMapping("/api/journals")
    @app.mizan.platform.web.Idempotent
    @org.springframework.web.bind.annotation.ResponseStatus(org.springframework.http.HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('journals:create')")
    @Operation(summary = "Submit a manual journal for approval", description = "Every manual journal is an ADJUSTMENT journal and needs a MANUAL_JOURNAL approval (r2b L1). 422 "
                    + "unbalanced_journal_request, control_account_not_allowed, account_not_postable, invalid_tax_tag, "
                    + "period_not_found; 409 /problems/period-closed when the date's period is CLOSED.")
    public ManualJournalSubmission submit(
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestBody ManualJournalRequest request) {
        return journals.submit(request);
    }
}
