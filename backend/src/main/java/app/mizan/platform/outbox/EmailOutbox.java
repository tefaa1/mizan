package app.mizan.platform.outbox;

import app.mizan.platform.documents.DocumentKind;
import app.mizan.platform.documents.DocumentRef;
import app.mizan.platform.documents.Documents;
import app.mizan.platform.documents.NewDocument;
import app.mizan.platform.jobs.JobQueue;
import app.mizan.platform.time.AppClock;
import app.mizan.platform.web.DomainException;
import java.nio.charset.StandardCharsets;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * {@link Outbox}: an e-mail becomes an EMAIL document (an RFC 822 message, {@code message/rfc822}) whose metadata holds
 * the recipients, the subject, the attachments' document ids and the delivery status (QUEUED, then SENT), and the job
 * {@value #SEND_JOB} {documentId}, which marks it sent. Nothing leaves the machine.
 */
@Service
class EmailOutbox implements Outbox {

    static final String SEND_JOB = "platform.send-email";
    static final String QUEUED = "QUEUED";
    static final String SENT = "SENT";

    /** A plausible address without whitespace or header-breaking characters. */
    private static final Pattern ADDRESS = Pattern.compile("[^\\s@<>,;\"]+@[^\\s@<>,;\"]+\\.[^\\s@<>,;\"]+");

    private static final DateTimeFormatter FILE_STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")
            .withZone(ZoneOffset.UTC);

    private final Documents documents;
    private final JobQueue jobs;
    private final AppClock clock;
    private final JsonMapper json;
    private final MailSpool spool;

    EmailOutbox(Documents documents, JobQueue jobs, AppClock clock, JsonMapper json, MailSpool spool) {
        this.spool = spool;
        this.documents = documents;
        this.jobs = jobs;
        this.clock = clock;
        this.json = json;
    }

    @Override
    @Transactional
    public DocumentRef queueEmail(EmailMessage message) {
        return queue(message, null);
    }

    @Override
    @Transactional
    public DocumentRef queueSecretEmail(EmailMessage message, String secret) {
        return queue(message, java.util.Objects.requireNonNull(secret, "secret"));
    }

    private DocumentRef queue(EmailMessage message, String secret) {
        if (message.to().isEmpty()) {
            throw DomainException.badRequest("invalid_email", "An e-mail needs at least one recipient.");
        }
        for (String address : message.to()) {
            if (address == null || !ADDRESS.matcher(address.strip()).matches()) {
                throw DomainException.badRequest("invalid_email", "'" + address + "' is not an e-mail address.");
            }
        }
        String subject = message.subject().replaceAll("[\\r\\n]+", " ").strip();
        List<String> to = message.to().stream().map(String::strip).toList();
        var now = clock.instant();

        ObjectNode metadata = json.createObjectNode();
        ArrayNode recipients = metadata.putArray("to");
        to.forEach(recipients::add);
        metadata.put("subject", subject);
        ArrayNode attachments = metadata.putArray("attachments");
        for (DocumentRef attachment : message.attachments()) {
            ObjectNode node = attachments.addObject();
            node.put("documentId", attachment.id().toString());
            node.put("fileName", attachment.fileName());
            node.put("contentType", attachment.contentType());
            node.put("sizeBytes", attachment.sizeBytes());
        }
        metadata.put("status", QUEUED);
        metadata.put("queuedAt", now.toString());

        StringBuilder rfc822 = new StringBuilder()
                .append("To: ").append(String.join(", ", to)).append("\r\n")
                .append("Subject: ").append(subject).append("\r\n")
                .append("Date: ").append(DateTimeFormatter.RFC_1123_DATE_TIME.format(now.atOffset(ZoneOffset.UTC)))
                .append("\r\n")
                .append("MIME-Version: 1.0\r\n")
                .append("Content-Type: text/plain; charset=UTF-8\r\n");
        for (DocumentRef attachment : message.attachments()) {
            rfc822.append("X-Mizan-Attachment: ").append(attachment.id()).append("; filename=\"")
                    .append(attachment.fileName().replace("\"", "'")).append("\"\r\n");
        }
        rfc822.append("\r\n");
        String headers = rfc822.toString();
        String body = message.bodyText().replace("\r\n", "\n").replace("\n", "\r\n");
        rfc822.append(secret == null ? body : body.replace(SECRET, "[left out]"));

        String fileName = "email-" + FILE_STAMP.format(now) + ".eml";
        DocumentRef stored = documents.store(new NewDocument(message.entityId(), DocumentKind.EMAIL,
                message.subjectType(), message.subjectId(), null, fileName, "message/rfc822", metadata),
                rfc822.toString().getBytes(StandardCharsets.UTF_8));
        if (secret != null) {
            // before the commit: when the spool cannot be written the invitation is not created either
            spool.write(stored.id(), headers + body.replace(SECRET, secret));
        }
        jobs.enqueue(SEND_JOB, Map.of("documentId", stored.id().toString()));
        return stored;
    }
}
