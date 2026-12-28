package app.mizan.platform.documents;

import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.security.CurrentUser;
import app.mizan.platform.tenancy.TenantContext;
import app.mizan.platform.web.DomainException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import app.mizan.platform.tenancy.EntityScope;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@link Documents} on {@code document} (row-level security by tenant and, for entity-owned documents, entity scope)
 * and {@code document_blob} (bytes once per SHA-256, unreachable for the application role except through
 * {@code platform_put_blob} and {@code platform_read_document}). Every stored document is audited.
 */
@Service
class DocumentService implements Documents {

    /** Longest file name kept; longer names are cut, keeping the extension. */
    static final int MAX_FILE_NAME = 200;

    private static final String SELECT = """
            select id, entity_id, kind, subject_type, subject_id, subject_key, file_name, content_type, size_bytes,
                   sha256, created_at
            from document
            """;

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final AuditLog audit;
    private final CurrentUser currentUser;

    DocumentService(JdbcClient jdbc, JsonMapper json, AuditLog audit, CurrentUser currentUser) {
        this.jdbc = jdbc;
        this.json = json;
        this.audit = audit;
        this.currentUser = currentUser;
    }

    @Override
    @Transactional
    public DocumentRef store(NewDocument document, byte[] content) {
        Objects.requireNonNull(document, "document");
        Objects.requireNonNull(content, "content");
        if (content.length > MAX_SIZE_BYTES) {
            throw new DomainException("document_too_large", "The file is larger than 25 MB.",
                    HttpStatus.CONTENT_TOO_LARGE, Map.of("maxBytes", MAX_SIZE_BYTES, "sizeBytes", content.length));
        }
        String fileName = safeFileName(document.fileName());
        String contentType = ContentSniffer.verify(document.contentType(), fileName, content);
        UUID tenantId = TenantContext.require();
        UUID partyId = EntityScope.portalPartyId().orElse(document.partyId());
        if ("image/jpeg".equals(contentType) || "image/png".equals(contentType)) {
            content = ImageScrubber.reencode(content, contentType);
        } else if (contentType.startsWith("image/")) {
            // no re-encoder for GIF and WEBP, so their metadata (GPS included) would be kept
            throw new DomainException("unsupported_image_type", "Upload the image as JPEG or PNG.",
                    HttpStatus.UNSUPPORTED_MEDIA_TYPE, Map.of("contentType", contentType));
        }
        if (partyId != null && document.subjectKey() == null) {
            Optional<UUID> same = jdbc.sql("select id from document where tenant_id = :t and party_id = :p and sha256 = :sha limit 1")
                    .param("t", tenantId).param("p", partyId).param("sha", sha256(content)).query(UUID.class).optional();
            if (same.isPresent()) {
                return find(same.get()).orElseThrow();
            }
        }
        if (document.subjectKey() != null && findBySubjectKey(document.subjectKey()).isPresent()) {
            throw duplicate(document.subjectKey());
        }
        byte[] sha256 = sha256(content);
        // the blob table is not the application's: the function checks the digest and size and stores it once
        jdbc.sql("select platform_put_blob(:sha, :bytes)")
                .param("sha", sha256)
                .param("bytes", content)
                .query(Boolean.class)
                .single();
        UUID id = Ids.newId();
        try {
            jdbc.sql("""
                            insert into document (id, tenant_id, entity_id, kind, subject_type, subject_id, subject_key,
                                                  file_name, content_type, size_bytes, sha256, metadata, created_by, party_id)
                            values (:id, :tenantId, :entityId, :kind, :subjectType, :subjectId, :subjectKey, :fileName,
                                    :contentType, :size, :sha, cast(:metadata as jsonb), :createdBy, :partyId)
                            """)
                    .param("id", id)
                    .param("tenantId", tenantId)
                    .param("entityId", document.entityId())
                    .param("kind", document.kind().name())
                    .param("subjectType", document.subjectType())
                    .param("subjectId", document.subjectId())
                    .param("subjectKey", document.subjectKey())
                    .param("fileName", fileName)
                    .param("contentType", contentType)
                    .param("size", (long) content.length)
                    .param("sha", sha256)
                    .param("metadata", metadataJson(document.metadata()))
                    .param("createdBy", currentUser.isAuthenticated() ? currentUser.userId() : null)
                    .param("partyId", partyId)
                    .update();
        } catch (DuplicateKeyException e) {
            throw duplicate(document.subjectKey());
        }
        DocumentRef ref = find(id).orElseThrow();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("kind", ref.kind().name());
        data.put("fileName", ref.fileName());
        data.put("contentType", ref.contentType());
        data.put("sizeBytes", ref.sizeBytes());
        data.put("sha256", ref.sha256Hex());
        if (ref.subjectType() != null) {
            data.put("subjectType", ref.subjectType());
        }
        if (ref.subjectId() != null) {
            data.put("subjectId", ref.subjectId().toString());
        }
        String summary = "Stored " + ref.kind().name().toLowerCase() + " document " + ref.fileName();
        if (ref.entityId() != null) {
            audit.recordForEntity(ref.entityId(), "document.stored", "document", id.toString(), summary, data);
        } else {
            audit.record("document.stored", "document", id.toString(), summary, data);
        }
        return ref;
    }

    /** r2a 6.3: reading a payment file is audited. */
    @Transactional
    void auditPaymentFileRead(DocumentRef ref) {
        audit.record("document.payment_file_read", "document", ref.id().toString(),
                "Downloaded the payment file " + ref.fileName(), Map.of("fileName", ref.fileName()));
    }

    @Override
    @Transactional(readOnly = true)
    public byte[] read(UUID documentId) {
        try {
            byte[] bytes = jdbc.sql("select platform_read_document(:id)")
                    .param("id", documentId)
                    .query(byte[].class)
                    .single();
            if (bytes == null) {
                throw DomainException.notFound("Document", documentId);
            }
            return bytes;
        } catch (DataAccessException e) {
            if ("P0002".equals(sqlState(e))) {
                // another tenant's document, or outside the caller's entity scope: indistinguishable from none
                throw DomainException.notFound("Document", documentId);
            }
            throw e;
        }
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<DocumentRef> findBySubjectKey(String subjectKey) {
        return jdbc.sql(SELECT + "where tenant_id = :tenantId and subject_key = :subjectKey")
                .param("tenantId", TenantContext.require())
                .param("subjectKey", subjectKey)
                .query(DocumentService::ref)
                .optional();
    }

    /** The document, if visible to the caller. */
    @Transactional(readOnly = true)
    Optional<DocumentRef> find(UUID documentId) {
        return jdbc.sql(SELECT + "where tenant_id = :tenantId and id = :id")
                .param("tenantId", TenantContext.require())
                .param("id", documentId)
                .query(DocumentService::ref)
                .optional();
    }

    /** The visible documents of a kind, oldest first. */
    @Transactional(readOnly = true)
    List<DocumentRef> list(DocumentKind kind) {
        return jdbc.sql(SELECT + "where tenant_id = :tenantId and kind = :kind order by created_at, file_name, id")
                .param("tenantId", TenantContext.require())
                .param("kind", kind.name())
                .query(DocumentService::ref)
                .list();
    }

    /** The metadata of a visible document. */
    @Transactional(readOnly = true)
    Optional<JsonNode> metadata(UUID documentId) {
        return jdbc.sql("select metadata::text from document where tenant_id = :tenantId and id = :id")
                .param("tenantId", TenantContext.require())
                .param("id", documentId)
                .query(String.class)
                .optional()
                .map(json::readTree);
    }

    static byte[] sha256(byte[] content) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(content);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * The file name without any path (a browser may send {@code C:\fakepath\x.csv}) or control characters, at most
     * {@value #MAX_FILE_NAME} characters with the extension kept.
     */
    static String safeFileName(String fileName) {
        String name = fileName == null ? "" : fileName;
        int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        name = name.substring(slash + 1).replaceAll("\\p{Cntrl}", "").strip();
        if (name.isEmpty() || name.equals(".") || name.equals("..")) {
            throw DomainException.badRequest("invalid_file_name", "The file needs a name.");
        }
        if (name.length() > MAX_FILE_NAME) {
            int dot = name.lastIndexOf('.');
            String extension = dot > 0 && name.length() - dot <= 10 ? name.substring(dot) : "";
            name = name.substring(0, MAX_FILE_NAME - extension.length()) + extension;
        }
        return name;
    }

    private String metadataJson(JsonNode metadata) {
        if (metadata == null || metadata.isNull() || metadata.isMissingNode()) {
            return "{}";
        }
        if (!metadata.isObject()) {
            throw new IllegalArgumentException("Document metadata must be a JSON object");
        }
        return json.writeValueAsString(metadata);
    }

    private static DomainException duplicate(String subjectKey) {
        return new DomainException("duplicate", "A document is already stored under " + subjectKey + ".",
                HttpStatus.CONFLICT, Map.of("subjectKey", subjectKey == null ? "" : subjectKey));
    }

    private static DocumentRef ref(ResultSet rs, int row) throws SQLException {
        return new DocumentRef(rs.getObject("id", UUID.class), rs.getObject("entity_id", UUID.class),
                DocumentKind.valueOf(rs.getString("kind")), rs.getString("subject_type"),
                rs.getObject("subject_id", UUID.class), rs.getString("subject_key"), rs.getString("file_name"),
                rs.getString("content_type"), rs.getLong("size_bytes"), HexFormat.of().formatHex(rs.getBytes("sha256")),
                rs.getObject("created_at", OffsetDateTime.class).toInstant());
    }

    private static String sqlState(Throwable failure) {
        for (Throwable t = failure; t != null; t = t.getCause()) {
            if (t instanceof SQLException sql && sql.getSQLState() != null) {
                return sql.getSQLState();
            }
        }
        return null;
    }
}
