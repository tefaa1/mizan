package app.mizan.payables.portal;

import app.mizan.payables.internal.PortalService;
import app.mizan.platform.web.Idempotent;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.multipart.MultipartHttpServletRequest;

/**
 * The employee and supplier portal (r2a 6.4 Q1-Q5; audience {@code portal}). The party is always the session's.
 */
@RestController
@Tag(name = "Portal", description = "Employee and supplier self-service")
public class PortalController {

    private final PortalService portal;

    public PortalController(PortalService portal) {
        this.portal = portal;
    }

    @GetMapping("/api/portal/me")
    @PreAuthorize("hasAnyAuthority('portal:spend', 'portal:supplier')")
    @Operation(summary = "The portal user's profile, party, bank accounts and open balance")
    public PortalMe me() {
        return portal.me();
    }

    @GetMapping("/api/portal/spend")
    @PreAuthorize("hasAuthority('portal:spend')")
    @Operation(summary = "Own advances and claims; a line manager's team requests waiting for a decision")
    public PortalSpend spend() {
        return portal.spend();
    }

    @GetMapping("/api/portal/bills")
    @PreAuthorize("hasAnyAuthority('portal:spend', 'portal:supplier')")
    @Operation(summary = "Own bills, or (view=statement) the statement of account",
            description = "view=statement&from&to: opening, movements with running balance, closing.")
    public PortalBills bills(
            @RequestParam(name = "view", required = false) String view,
            @RequestParam(name = "from", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(name = "to", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return portal.bills(view, from, to);
    }

    @GetMapping("/api/portal/payments")
    @PreAuthorize("hasAnyAuthority('portal:spend', 'portal:supplier')")
    @Operation(summary = "Own payments with their remittance advice")
    public PortalPayments payments() {
        return portal.payments();
    }

    @PostMapping(path = "/api/portal/requests", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAnyAuthority('portal:spend', 'portal:supplier')")
    @Idempotent
    @Operation(summary = "Request an advance, submit a claim, upload a bill or propose a bank account",
            description = "Multipart: part command typed by kind (ADVANCE, CLAIM, BILL, BANK_ACCOUNT); receipts as "
                    + "parts named by each claim line's receiptPart, the supplier invoice as part invoice, the bank "
                    + "letter as part letter. Idempotency-Key required; 201.")
    public ResponseEntity<PortalRequestResult> request(
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestPart("command") PortalRequestCommand command,
            @RequestPart(name = "file", required = false) MultipartFile file,
            MultipartHttpServletRequest multipart) {
        Map<String, MultipartFile> parts = new LinkedHashMap<>(multipart.getFileMap());
        parts.remove("command");
        return ResponseEntity.status(HttpStatus.CREATED).body(portal.request(command, file, parts));
    }
}
