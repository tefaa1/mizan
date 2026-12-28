package app.mizan.platform.documents;

import java.time.Instant;
import java.util.UUID;

/**
 * A stored document ({@code document} row; its bytes live once per content in {@code document_blob}).
 *
 * @param sha256Hex lower-case hex SHA-256 of the content
 */
public record DocumentRef(UUID id, UUID entityId, DocumentKind kind, String subjectType, UUID subjectId,
        String subjectKey, String fileName, String contentType, long sizeBytes, String sha256Hex, Instant createdAt) {
}
