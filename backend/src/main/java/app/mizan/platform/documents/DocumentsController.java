package app.mizan.platform.documents;

import app.mizan.platform.web.DomainException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/** Downloads of stored documents, for any document the caller's tenant and entity scope can see. */
@RestController
@Tag(name = "Documents", description = "Stored files: uploads, evidence packs, exports, e-mails, samples")
public class DocumentsController {

    private final DocumentService documents;

    DocumentsController(DocumentService documents) {
        this.documents = documents;
    }

    @GetMapping("/api/documents/{id}/content")
    @Operation(summary = "Download a document",
            description = "Always an attachment with X-Content-Type-Options: nosniff. 404 for documents of other "
                    + "tenants or outside the caller's entity scope.")
    public ResponseEntity<byte[]> content(@PathVariable("id") UUID id) {
        DocumentRef document = documents.find(id).orElseThrow(() -> DomainException.notFound("Document", id));
        if (document.kind() == DocumentKind.PAYMENT_FILE) {
            boolean allowed = app.mizan.platform.security.SessionUser.current()
                    .map(u -> u.hasPermission("payments:release")).orElse(false);
            if (!allowed) {
                throw new DomainException("missing_permission", "Payment files need the payments:release permission.",
                        org.springframework.http.HttpStatus.FORBIDDEN, java.util.Map.of("permission", "payments:release"));
            }
            documents.auditPaymentFileRead(document);
        }
        if (document.kind() == DocumentKind.EMAIL && "app_user".equals(document.subjectType())
                && !app.mizan.platform.security.SessionUser.current().map(u -> u.hasPermission("admin:users"))
                        .orElse(false)) {
            throw new DomainException("missing_permission", "Mail about user accounts needs the admin:users permission.",
                    org.springframework.http.HttpStatus.FORBIDDEN, java.util.Map.of("permission", "admin:users"));
        }
        return download(document, documents.read(id));
    }

    /** The download response of a document: attachment, its content type, never sniffed, never cached. */
    static ResponseEntity<byte[]> download(DocumentRef document, byte[] content) {
        MediaType type;
        try {
            type = MediaType.parseMediaType(document.contentType());
        } catch (RuntimeException e) {
            type = MediaType.APPLICATION_OCTET_STREAM;
        }
        return ResponseEntity.ok()
                .contentType(type)
                .contentLength(content.length)
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename(document.fileName(), StandardCharsets.UTF_8)
                        .build()
                        .toString())
                .header("X-Content-Type-Options", "nosniff")
                .header("Content-Security-Policy", "default-src 'none'; sandbox")
                .cacheControl(CacheControl.noStore())
                .body(content);
    }
}
