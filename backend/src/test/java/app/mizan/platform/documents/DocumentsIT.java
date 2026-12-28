package app.mizan.platform.documents;

import static app.mizan.platform.TestSandbox.ACCOUNTANT;
import static app.mizan.platform.security.DemoBrowser.json;
import static app.mizan.platform.tenancy.TestTenants.asSystem;
import static app.mizan.platform.tenancy.TestTenants.owner;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import app.mizan.platform.PlatformServicesTest;
import app.mizan.platform.TestSandbox;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.jobs.JobHandler;
import app.mizan.platform.jobs.TestJobRunners;
import app.mizan.platform.outbox.EmailMessage;
import app.mizan.platform.outbox.Outbox;
import app.mizan.platform.web.DomainException;
import java.util.Map;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * Documents (PRODUCT 8.5): content-addressed blobs shared across tenants (stored once), documents read only through
 * row-level security, the 25 MB cap, content sniffing, safe downloads; the e-mail outbox and the tour's sample files.
 */
@PlatformServicesTest
class DocumentsIT {

    @Autowired
    MockMvc mvc;

    @Autowired
    Documents documents;

    @Autowired
    Outbox outbox;

    @Autowired
    ApplicationContext context;

    @Autowired
    PlatformTransactionManager transactionManager;

    @Autowired
    JsonMapper json;

    TestSandbox sandbox;
    TransactionTemplate transactions;

    @BeforeEach
    void sandbox() {
        transactions = new TransactionTemplate(transactionManager);
        sandbox = TestSandbox.create(mvc);
    }

    @Test
    void identicalContentIsStoredOnceAndReadBack() {
        byte[] content = ("date,amount\n2026-12-01," + UUID.randomUUID() + "\n").getBytes(StandardCharsets.UTF_8);

        DocumentRef first = store(DocumentKind.UPLOAD, "bank-a.csv", "text/csv", content, null);
        DocumentRef second = store(DocumentKind.UPLOAD, "bank-b.csv", "text/csv", content, null);

        assertThat(first.id()).isNotEqualTo(second.id());
        assertThat(first.sha256Hex()).isEqualTo(second.sha256Hex()).hasSize(64);
        assertThat(owner().sql("select count(*) from document_blob where encode(sha256, 'hex') = :sha")
                .param("sha", first.sha256Hex()).query(Long.class).single()).isEqualTo(1);
        byte[] read = asSystem(transactions, sandbox.tenantId(), status -> documents.read(second.id()));
        assertThat(read).isEqualTo(content);
        assertThat(owner().sql("select action from audit_event where tenant_id = :t and subject_id = :id")
                .param("t", sandbox.tenantId()).param("id", first.id().toString()).query(String.class).list())
                .containsExactly("document.stored");
    }

    @Test
    void downloadsAreAttachmentsThatAreNeverSniffed() throws Exception {
        byte[] content = "%PDF-1.7\n%fake but well-formed enough\n".getBytes(StandardCharsets.US_ASCII);
        DocumentRef pdf = store(DocumentKind.EVIDENCE_PACK, "Claim pack \u0645\u064a\u0632\u0627\u0646.pdf",
                "application/pdf", content, null);

        MvcResult result = mvc.perform(get("/api/documents/{id}/content", pdf.id())
                .with(sandbox.as(ACCOUNTANT))).andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        assertThat(result.getResponse().getContentAsByteArray()).isEqualTo(content);
        assertThat(result.getResponse().getContentType()).isEqualTo("application/pdf");
        assertThat(result.getResponse().getHeader("Content-Disposition")).startsWith("attachment;")
                .contains("filename*=UTF-8''Claim%20pack%20");
        assertThat(result.getResponse().getHeader("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(result.getResponse().getHeader("Content-Security-Policy")).contains("sandbox");
    }

    @Test
    void documentsOfOtherTenantsAreNotFound() throws Exception {
        DocumentRef mine = store(DocumentKind.UPLOAD, "mine.csv", "text/csv",
                "a,b\n1,2\n".getBytes(StandardCharsets.UTF_8), null);
        TestSandbox other = TestSandbox.create(mvc);

        MvcResult result = mvc.perform(get("/api/documents/{id}/content", mine.id())
                .with(other.as(ACCOUNTANT))).andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(404);
        assertThatThrownBy(() -> asSystem(transactions, other.tenantId(), status -> documents.read(mine.id())))
                .isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo("not_found"));
    }

    @Test
    void refusesOversizedAndDisguisedContent() {
        byte[] tooLarge = new byte[(int) Documents.MAX_SIZE_BYTES + 1];
        assertThatThrownBy(() -> store(DocumentKind.UPLOAD, "big.bin", "application/octet-stream", tooLarge, null))
                .isInstanceOfSatisfying(DomainException.class, e -> {
                    assertThat(e.code()).isEqualTo("document_too_large");
                    assertThat(e.status().value()).isEqualTo(413);
                });

        byte[] exe = {'M', 'Z', (byte) 0x90, 0, 3, 0, 0, 0};
        assertThatThrownBy(() -> store(DocumentKind.UPLOAD, "statement.pdf", "application/pdf", exe, null))
                .isInstanceOfSatisfying(DomainException.class, e -> {
                    assertThat(e.code()).isEqualTo("content_type_mismatch");
                    assertThat(e.status().value()).isEqualTo(415);
                });
    }

    /** SEC-9: nothing re-encodes GIF and WEBP, so their metadata would be stored and served. */
    @Test
    void refusesImagesItCannotStrip() {
        byte[] gif = "GIF89a\1\0\1\0\0\0\0;".getBytes(StandardCharsets.ISO_8859_1);
        byte[] webp = "RIFF\32\0\0\0WEBPVP8L\15\0\0\0/\0\0\0\20\7\20\21\21\210\210\376\7\0"
                .getBytes(StandardCharsets.ISO_8859_1);
        for (Map.Entry<String, byte[]> image : Map.of("gif", gif, "webp", webp).entrySet()) {
            assertThatThrownBy(() -> store(DocumentKind.UPLOAD, "receipt." + image.getKey(), "image/" + image.getKey(),
                    image.getValue(), null)).as(image.getKey())
                    .isInstanceOfSatisfying(DomainException.class, e -> {
                        assertThat(e.code()).isEqualTo("unsupported_image_type");
                        assertThat(e.status().value()).isEqualTo(415);
                    });
        }
    }

    @Test
    void aSubjectKeyNamesOneDocument() {
        String key = "statement:" + UUID.randomUUID();
        store(DocumentKind.UPLOAD, "a.csv", "text/csv", "x\n".getBytes(StandardCharsets.UTF_8), key);

        assertThatThrownBy(() -> store(DocumentKind.UPLOAD, "b.csv", "text/csv",
                "y\n".getBytes(StandardCharsets.UTF_8), key))
                .isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo("duplicate"));
        Optional<DocumentRef> found = asSystem(transactions, sandbox.tenantId(),
                status -> documents.findBySubjectKey(key));
        assertThat(found)
                .hasValueSatisfying(document -> assertThat(document.fileName()).isEqualTo("a.csv"));
    }

    @Test
    void fileNamesLoseTheirPath() {
        DocumentRef ref = store(DocumentKind.UPLOAD, "C:\\Users\\x\\..\\statement.csv", "text/csv",
                "x\n".getBytes(StandardCharsets.UTF_8), null);

        assertThat(ref.fileName()).isEqualTo("statement.csv");
    }

    @Test
    void queuedEmailsAreStoredAndMarkedSentByTheJob() throws Exception {
        DocumentRef attachment = store(DocumentKind.EVIDENCE_PACK, "pack.pdf", "application/pdf",
                "%PDF-1.7\n".getBytes(StandardCharsets.US_ASCII), null);

        DocumentRef mail = asSystem(transactions, sandbox.tenantId(), status -> outbox.queueEmail(new EmailMessage(
                sandbox.entityId(), List.of("claims@swift-couriers.example"), "Claim CL-1\r\nBcc: x@evil.example",
                "Please find the claim pack attached.", List.of(attachment), "claim", Ids.newId())));

        MvcResult queued = mvc.perform(get("/api/outbox").with(sandbox.as(ACCOUNTANT))).andReturn();
        assertThat(queued.getResponse().getStatus()).isEqualTo(200);
        assertThat((List<String>) json(queued, "$.items[*].documentId")).contains(mail.id().toString());
        assertThat((String) json(queued, "$.items[0].subject")).doesNotContain("\n").doesNotContain("\r");
        assertThat((String) json(queued, "$.items[0].status")).isEqualTo("QUEUED");
        String rendered = asSystem(transactions, sandbox.tenantId(),
                status -> new String(documents.read(mail.id()), StandardCharsets.UTF_8));
        assertThat(rendered)
                .contains("To: claims@swift-couriers.example").contains("pack.pdf");

        TestJobRunners.runDue(context, context.getBeansOfType(JobHandler.class).values().stream()
                .filter(handler -> handler.type().equals("platform.send-email")).toArray(JobHandler[]::new));

        MvcResult sent = mvc.perform(get("/api/outbox").with(sandbox.as(ACCOUNTANT))).andReturn();
        assertThat((String) json(sent, "$.items[0].status")).isEqualTo("SENT");
        assertThat(owner().sql("select count(*) from audit_event where tenant_id = :t and action = 'email.sent'")
                .param("t", sandbox.tenantId()).query(Long.class).single()).isEqualTo(1);
    }

    /** SEC-A6: the outbox is readable by everybody in the back office; an invitation link in it would be a login. */
    @Test
    void aSecretInAMailReachesOnlyTheOperatorsSpool() throws Exception {
        DocumentRef mail = asSystem(transactions, sandbox.tenantId(), status -> outbox.queueSecretEmail(new EmailMessage(
                sandbox.entityId(), List.of("new@mizan.example"), "Your Mizan invitation",
                "Open /enrol?token=" + Outbox.SECRET + " now", List.of(), "app_user", Ids.newId()), "s3cr3t-token"));

        String stored = asSystem(transactions, sandbox.tenantId(),
                status -> new String(documents.read(mail.id()), StandardCharsets.UTF_8));
        assertThat(stored).contains("Open /enrol?token=[left out] now").doesNotContain("s3cr3t-token");
        java.nio.file.Path spooled = java.nio.file.Path.of(System.getProperty("java.io.tmpdir"), "mizan-outbox",
                mail.id() + ".eml");
        assertThat(java.nio.file.Files.readString(spooled)).contains("token=s3cr3t-token");
        java.nio.file.Files.delete(spooled);

        assertThat((List<String>) json(mvc.perform(get("/api/outbox").with(sandbox.as(ACCOUNTANT))).andReturn(),
                "$.items[*].documentId")).doesNotContain(mail.id().toString());
        assertThat(mvc.perform(get("/api/documents/{id}/content", mail.id()).with(sandbox.as(ACCOUNTANT))).andReturn()
                .getResponse().getStatus()).isEqualTo(403);
        assertThat((List<String>) json(mvc.perform(get("/api/outbox").with(sandbox.as(ACCOUNTANT, "admin:users")))
                .andReturn(), "$.items[*].documentId")).contains(mail.id().toString());
    }

    @Test
    void sampleFilesOfTheTourAreListedAndDownloadable() throws Exception {
        byte[] csv = "date,amount\n2026-11-30,100.00\n".getBytes(StandardCharsets.UTF_8);
        asSystem(transactions, sandbox.tenantId(), status -> documents.store(new NewDocument(sandbox.entityId(),
                DocumentKind.SAMPLE, null, null, null, "swift-remittance.csv", "text/csv",
                json.readTree("{\"description\": \"A courier remittance\", \"tourStep\": \"R1-2\"}")), csv));

        MvcResult list = sandbox.browser().get("/api/demo/files");
        assertThat(list.getResponse().getStatus()).isEqualTo(200);
        assertThat((List<String>) json(list, "$[*].name")).contains("swift-remittance.csv");
        assertThat((List<String>) json(list, "$[*].tourStep")).contains("R1-2");

        MvcResult file = sandbox.browser().get("/api/demo/files/swift-remittance.csv");
        assertThat(file.getResponse().getStatus()).isEqualTo(200);
        assertThat(file.getResponse().getContentAsByteArray()).isEqualTo(csv);
        assertThat(sandbox.browser().get("/api/demo/files/missing.csv").getResponse().getStatus()).isEqualTo(404);
    }

    private DocumentRef store(DocumentKind kind, String fileName, String contentType, byte[] content,
            String subjectKey) {
        return asSystem(transactions, sandbox.tenantId(), status -> documents.store(new NewDocument(
                sandbox.entityId(), kind, null, null, subjectKey, fileName, contentType, null), content));
    }
}
