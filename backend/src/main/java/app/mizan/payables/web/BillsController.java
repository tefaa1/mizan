package app.mizan.payables.web;

import app.mizan.payables.internal.PayablesCommands;
import app.mizan.payables.internal.PayablesQueries;
import app.mizan.platform.entity.EntityContext;
import app.mizan.platform.entity.EntityMode;
import app.mizan.platform.entity.RequiresMode;
import app.mizan.platform.web.PageResponse;
import app.mizan.platform.web.Problems;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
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
 * Bills, credit and debit notes, expense claims (r2a 6.5 B1-B4). Books mode only.
 */
@RestController
@RequiresMode(EntityMode.BOOKS)
@Tag(name = "Payables", description = "Bills, expense claims, payment runs and payments")
public class BillsController {

    private final EntityContext entity;
    private final PayablesQueries queries;
    private final PayablesCommands commands;

    public BillsController(EntityContext entity, PayablesQueries queries, PayablesCommands commands) {
        this.entity = entity;
        this.queries = queries;
        this.commands = commands;
    }

    @GetMapping("/api/bills")
    @PreAuthorize("hasAuthority('payables:read')")
    @Operation(summary = "List bills", description = "Filters combine with AND; sorted by due date.")
    public PageResponse<BillSummary> list(
            @RequestParam(name = "kind", required = false) String kind,
            @RequestParam(name = "state", required = false) String state,
            @RequestParam(name = "partyId", required = false) UUID partyId,
            @RequestParam(name = "dueFrom", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dueFrom,
            @RequestParam(name = "dueTo", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dueTo,
            @RequestParam(name = "q", required = false) String q,
            @RequestParam(name = "page", required = false) Integer page,
            @RequestParam(name = "size", required = false) Integer size) {
        return queries.bills(entity.requireEntityId(), kind, state, partyId, dueFrom, dueTo, q, page, size);
    }

    @GetMapping("/api/bills/{id}")
    @PreAuthorize("hasAuthority('payables:read')")
    @Operation(summary = "Read a bill with its lines", description = "ETag = version.")
    public ResponseEntity<BillDetail> get(
            @PathVariable("id") UUID id) {
        return withEtag(HttpStatus.OK, queries.bill(entity.requireEntityId(), id));
    }

    @PutMapping(path = "/api/bills/{id}", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAuthority('bills:manage')")
    @Operation(summary = "Create (If-None-Match: *) or update a bill (multipart: command and attachments)",
            description = "Create answers 201 DRAFT; update (If-Match) edits DRAFT, RETURNED_FOR_INFO and REJECTED "
                    + "bills (the last two go back to DRAFT). 409 duplicate_bill (existingBillId).")
    public ResponseEntity<BillDetail> upsert(
            @PathVariable("id") UUID id,
            @RequestHeader(name = "If-Match", required = false) String ifMatch,
            @RequestHeader(name = "If-None-Match", required = false) String ifNoneMatch,
            @RequestPart("command") BillUpsertRequest command,
            @RequestPart(name = "attachment", required = false) MultipartFile attachment) {
        UUID entityId = entity.requireEntityId();
        boolean create = "*".equals(ifNoneMatch == null ? null : ifNoneMatch.strip());
        commands.upsertBill(entityId, id, create, ifMatch, command, attachment);
        return withEtag(create ? HttpStatus.CREATED : HttpStatus.OK, queries.bill(entityId, id));
    }

    @PostMapping("/api/bills/{id}/transitions")
    @PreAuthorize("hasAuthority('bills:manage')")
    @Operation(summary = "Submit, void, hold or release a bill",
            description = "to: SUBMITTED (422 coding_incomplete, 409 duplicate_suspected unless "
                    + "acknowledgeDuplicates), VOIDED (409 bill_allocated), ON_HOLD, OFF_HOLD. If-Match required.")
    public ResponseEntity<BillDetail> transition(
            @PathVariable("id") UUID id,
            @RequestHeader(name = "If-Match", required = false) String ifMatch,
            @RequestBody BillTransitionRequest request) {
        UUID entityId = entity.requireEntityId();
        queries.bill(entityId, id);
        commands.billTransition(id, ifMatch, request);
        return withEtag(HttpStatus.OK, queries.bill(entityId, id));
    }

    static ResponseEntity<BillDetail> withEtag(HttpStatus status, BillDetail body) {
        return ResponseEntity.status(status).header(HttpHeaders.ETAG, Problems.etag(body.version())).body(body);
    }
}
