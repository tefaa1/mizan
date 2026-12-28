package app.mizan.platform.documents;

import java.util.Objects;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/**
 * A document to store with {@link Documents#store}.
 *
 * @param entityId    the owning legal entity; null for tenant-wide documents (visible to every entity scope)
 * @param subjectType what the document belongs to, e.g. {@code import_file}, {@code claim}; may be null
 * @param subjectId   the subject's id; may be null
 * @param subjectKey  a business key, unique per tenant when not null (e.g. {@code export:TB:<entity>:2026-11:1});
 *                    storing a second document under the same key is refused
 * @param fileName    the name shown and used for downloads
 * @param contentType the MIME type, e.g. {@code text/csv}
 * @param metadata    a JSON object of extra facts (null = {})
 */
public record NewDocument(UUID entityId, DocumentKind kind, String subjectType, UUID subjectId, String subjectKey,
        String fileName, String contentType, JsonNode metadata, UUID partyId) {

    /** Without a party (R1 form). r2a: {@code partyId} fences the document to that party's portal users. */
    public NewDocument(UUID entityId, DocumentKind kind, String subjectType, UUID subjectId, String subjectKey,
            String fileName, String contentType, JsonNode metadata) {
        this(entityId, kind, subjectType, subjectId, subjectKey, fileName, contentType, metadata, null);
    }


    public NewDocument {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(fileName, "fileName");
        Objects.requireNonNull(contentType, "contentType");
    }
}
