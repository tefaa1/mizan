package app.mizan.platform.outbox;

import app.mizan.platform.documents.DocumentRef;

/**
 * Queues outgoing e-mail as EMAIL documents and the job {@code platform.send-email {documentId}} (simulated send; the
 * outbox screen lists what was "sent"). Joins the caller's transaction.
 *
 * <p>Implemented by the platform (P2).
 */
public interface Outbox {

    /** Stores the message and queues its (simulated) delivery. */
    DocumentRef queueEmail(EmailMessage message);

    /**
     * Queues a message with a one-time secret (an invitation link). {@code message.bodyText()} contains
     * {@link #SECRET}: the stored document, which the API serves, says the secret was left out, and only the operator's
     * mail spool gets the text with {@code secret} in its place.
     */
    DocumentRef queueSecretEmail(EmailMessage message, String secret);

    /** Placeholder of the secret in the body of {@link #queueSecretEmail}. */
    String SECRET = "{secret}";
}
