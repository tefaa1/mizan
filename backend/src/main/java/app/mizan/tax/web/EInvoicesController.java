package app.mizan.tax.web;

import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.entity.EntityContext;
import app.mizan.platform.entity.EntityMode;
import app.mizan.platform.entity.RequiresMode;
import app.mizan.platform.jobs.JobQueue;
import app.mizan.platform.web.CursorPage;
import app.mizan.platform.web.DomainException;
import app.mizan.platform.web.Idempotent;
import app.mizan.tax.SyncEtaDocuments;
import app.mizan.tax.TaxJobs;
import app.mizan.tax.internal.EInvoiceQueries;
import app.mizan.tax.internal.KsaEvidence;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.LocalDate;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * E-invoices received and issued (r2a 6.6 T1-T2; r2c E5; r2-integration 4.2, D-W1): one list, the ETA sync (JSON)
 * and the KSA evidence forms (multipart).
 */
@RestController
@Tag(name = "Tax", description = "Effective-dated tax codes with their sources (verify per client)")
public class EInvoicesController {

    private final EntityContext entity;
    private final EInvoiceQueries queries;
    private final JobQueue jobs;
    private final AuditLog audit;
    private final KsaEvidence ksa;

    EInvoicesController(EntityContext entity, EInvoiceQueries queries, JobQueue jobs, AuditLog audit,
            KsaEvidence ksa) {
        this.entity = entity;
        this.queries = queries;
        this.jobs = jobs;
        this.audit = audit;
        this.ksa = ksa;
    }

    @GetMapping("/api/e-invoices")
    @PreAuthorize("hasAuthority('tax:read')")
    @Operation(summary = "List e-invoice documents",
            description = "Received (ETA sync, KSA UBL and QR evidence) and issued (ETA Sent, e-receipt CSV) documents "
                    + "of the entity, newest first, keyset-paged. `?id=` returns the one full row as a single-item "
                    + "page (no detail endpoint). Data of the ETA mock is labeled \"Mock provider\" in the UI.")
    public CursorPage<EInvoiceDto> list(
            @RequestParam(name = "id", required = false) UUID id,
            @RequestParam(name = "direction", required = false) String direction,
            @RequestParam(name = "source", required = false) String source,
            @RequestParam(name = "countryPack", required = false) String countryPack,
            @RequestParam(name = "status", required = false) String status,
            @RequestParam(name = "evidenceStatus", required = false) String evidenceStatus,
            @RequestParam(name = "issuedFrom", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate issuedFrom,
            @RequestParam(name = "issuedTo", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate issuedTo,
            @RequestParam(name = "counterpartyPartyId", required = false) UUID counterpartyPartyId,
            @RequestParam(name = "cursor", required = false) String cursor,
            @RequestParam(name = "limit", required = false) Integer limit,
            @RequestParam(name = "documentType", required = false) String documentType,
            @RequestParam(name = "q", required = false) String q) {
        UUID entityId = entity.requireEntityId();
        if (id != null) {
            return CursorPage.last(java.util.List.of(queries.one(entityId, id)));
        }
        return queries.list(entityId, new EInvoiceQueries.Filter(direction, source, countryPack, status,
                evidenceStatus, documentType, counterpartyPartyId, issuedFrom, issuedTo, q), cursor, limit);
    }

    @PostMapping(path = "/api/e-invoices", consumes = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasAuthority('tax:prepare')")
    @Transactional
    @Operation(summary = "Start an ETA sync (JSON action SYNC)",
            description = "202 with the job; a sync of the entity and direction already waiting or running is not "
                    + "queued again (status ALREADY_QUEUED). Without from/to the window is the last synced day "
                    + "minus 3 days to today, split into 30-day windows.")
    public ResponseEntity<EInvoiceSyncAccepted> sync(
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestBody EInvoiceSyncRequest request) {
        if (request == null || !"SYNC".equals(request.action())) {
            throw DomainException.badRequest("validation_failed", "action must be SYNC.");
        }
        String direction = Optional.ofNullable(request.direction()).orElse("RECEIVED").toUpperCase(Locale.ROOT);
        if (!direction.equals("RECEIVED") && !direction.equals("SENT")) {
            throw DomainException.badRequest("validation_failed", "direction must be RECEIVED or SENT.");
        }
        if ((request.from() == null) != (request.to() == null)
                || (request.from() != null && request.from().isAfter(request.to()))) {
            throw DomainException.badRequest("validation_failed", "Give both from and to, from not after to.");
        }
        UUID entityId = entity.requireEntityId();
        Optional<UUID> job = jobs.enqueueOnce(TaxJobs.SYNC_ETA, "eta-sync:" + entityId + ":" + direction,
                new SyncEtaDocuments(entityId, direction, request.from(), request.to(), null));
        audit.record("einvoice.sync_requested", "legal_entity", entityId.toString(),
                "ETA " + direction + " sync requested", Map.of("direction", direction, "queued", job.isPresent()));
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(new EInvoiceSyncAccepted(job.orElse(null),
                job.isPresent() ? "QUEUED" : "ALREADY_QUEUED", direction, request.from(), request.to()));
    }

    @PostMapping(path = "/api/e-invoices", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAuthority('tax:prepare')")
    @Idempotent
    @RequiresMode(EntityMode.BOOKS)
    @Operation(summary = "Upload a UBL invoice or check a KSA QR code (multipart)",
            description = "Exactly one KSA form: part `file` (UBL 2.1 XML, at most 2 MB), or fields `billId` and "
                    + "`qrText` (also accepted as a JSON part `command`). 201 with the stored evidence; 200 with "
                    + "duplicateOf for a byte-identical file or the same QR text on the same bill. Any DOCTYPE is "
                    + "refused (400 xml_doctype_forbidden).")
    public ResponseEntity<EvidenceResult> upload(
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestPart(name = "command", required = false) EvidenceUploadCommand command,
            @RequestPart(name = "file", required = false) MultipartFile file,
            @RequestParam(name = "billId", required = false) UUID billId,
            @RequestParam(name = "qrText", required = false) String qrText) {
        UUID entityId = entity.requireEntityId();
        UUID bill = billId != null ? billId : command == null ? null : command.billId();
        String qr = qrText != null ? qrText : command == null ? null : command.qrText();
        boolean fileForm = file != null && !file.isEmpty();
        boolean qrForm = bill != null || (qr != null && !qr.isBlank());
        if (fileForm == qrForm) {
            throw DomainException.badRequest("validation_failed",
                    "Send exactly one form: a UBL file, or billId with qrText.");
        }
        KsaEvidence.Result result;
        if (fileForm) {
            if (file.getSize() > KsaEvidence.MAX_BYTES) {
                throw new DomainException("file_too_large", "The file is larger than 2 MB.",
                        HttpStatus.CONTENT_TOO_LARGE);
            }
            String type = Optional.ofNullable(file.getContentType()).orElse("").toLowerCase(Locale.ROOT);
            String name = Optional.ofNullable(file.getOriginalFilename()).orElse("").toLowerCase(Locale.ROOT);
            if (!type.contains("xml") && !name.endsWith(".xml")) {
                throw new DomainException("unsupported_media_type", "Upload a UBL 2.1 XML file.",
                        HttpStatus.UNSUPPORTED_MEDIA_TYPE);
            }
            try {
                result = ksa.uploadUbl(entityId, file.getBytes());
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        } else {
            result = ksa.checkQr(entityId, bill, qr);
        }
        EInvoiceDto document = queries.one(entityId, result.documentId());
        EvidenceResult body = new EvidenceResult(result.documentId(), result.duplicateOf(), result.evidenceStatus(),
                document.checks(), document.billId(), document, document.qrFields(), result.draftBillRequested());
        return ResponseEntity.status(result.duplicateOf() == null ? HttpStatus.CREATED : HttpStatus.OK).body(body);
    }
}
