package app.mizan.platform.documents;

import java.util.Optional;
import java.util.UUID;

/**
 * Stores and reads documents (ADR-010). Bytes are deduplicated by SHA-256 in {@code document_blob}, which the
 * application role cannot touch: they go in through {@code platform_put_blob} and come out through
 * {@code platform_read_document}, which checks that the caller's tenant and entity scope can see the document row.
 * Calls join the caller's transaction.
 *
 * <p>Implemented by the platform (P2).
 */
public interface Documents {

    /** Upper bound of a document's size: 25 MB (also a CHECK on {@code document.size_bytes}). */
    long MAX_SIZE_BYTES = 25L * 1024 * 1024;

    /**
     * Stores the content and a document row for it.
     *
     * @throws app.mizan.platform.web.DomainException 413 {@code document_too_large} over {@link #MAX_SIZE_BYTES},
     *         409 {@code duplicate} when the subject key is taken
     */
    DocumentRef store(NewDocument document, byte[] content);

    /** The content of a document visible to the caller. */
    byte[] read(UUID documentId);

    /** The document stored under a subject key, if visible to the caller. */
    Optional<DocumentRef> findBySubjectKey(String subjectKey);
}
