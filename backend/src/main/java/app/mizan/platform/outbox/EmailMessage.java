package app.mizan.platform.outbox;

import app.mizan.platform.documents.DocumentRef;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * An e-mail to queue in the outbox. Nothing leaves the machine: the outbox stores it as an EMAIL document and a job
 * marks it sent (simulated), so the demo can show what would have been sent.
 *
 * @param entityId    the legal entity sending it; null for tenant-wide mail
 * @param to          recipient addresses
 * @param subject     subject line
 * @param bodyText    plain-text body
 * @param attachments documents to attach (already stored)
 * @param subjectType what the mail is about (e.g. {@code claim}); may be null
 * @param subjectId   the subject's id; may be null
 */
public record EmailMessage(UUID entityId, List<String> to, String subject, String bodyText,
        List<DocumentRef> attachments, String subjectType, UUID subjectId) {

    public EmailMessage {
        to = List.copyOf(Objects.requireNonNull(to, "to"));
        Objects.requireNonNull(subject, "subject");
        Objects.requireNonNull(bodyText, "bodyText");
        attachments = attachments == null ? List.of() : List.copyOf(attachments);
    }
}
