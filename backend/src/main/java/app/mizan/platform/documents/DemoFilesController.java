package app.mizan.platform.documents;

import app.mizan.platform.security.ConditionalOnDemoMode;
import app.mizan.platform.web.DomainException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/**
 * The sample files of the guided tour (SPEC 6.3): SAMPLE documents of the caller's sandbox, which the seed builder
 * stores, so a visitor can download a statement and upload it again.
 */
@RestController
@ConditionalOnDemoMode
@Tag(name = "Demo", description = "Demo sessions, the business clock and the tour's sample files")
public class DemoFilesController {

    /**
     * A sample file.
     *
     * @param description what the tour does with it ({@code metadata.description}); may be null
     * @param tourStep    the tour step that uses it ({@code metadata.tourStep}); may be null
     */
    public record DemoFile(String name, String contentType, long sizeBytes, UUID documentId, String description,
            String tourStep) {
    }

    private final DocumentService documents;

    DemoFilesController(DocumentService documents) {
        this.documents = documents;
    }

    @GetMapping("/api/demo/files")
    @Operation(summary = "List the sample files of the tour (SAMPLE documents of the caller's sandbox)")
    public List<DemoFile> list() {
        return documents.list(DocumentKind.SAMPLE).stream().map(this::toFile).toList();
    }

    @GetMapping("/api/demo/files/{name}")
    @Operation(summary = "Download a sample file by name")
    public ResponseEntity<byte[]> download(@PathVariable("name") String name) {
        DocumentRef document = documents.list(DocumentKind.SAMPLE).stream()
                .filter(candidate -> candidate.fileName().equals(name))
                .findFirst()
                .orElseThrow(() -> DomainException.notFound("Sample file", name));
        return DocumentsController.download(document, documents.read(document.id()));
    }

    private DemoFile toFile(DocumentRef document) {
        JsonNode metadata = documents.metadata(document.id()).orElse(null);
        return new DemoFile(document.fileName(), document.contentType(), document.sizeBytes(), document.id(),
                text(metadata, "description"), text(metadata, "tourStep"));
    }

    private static String text(JsonNode metadata, String field) {
        JsonNode value = metadata == null ? null : metadata.get(field);
        return value == null || value.isNull() ? null : value.asString();
    }
}
