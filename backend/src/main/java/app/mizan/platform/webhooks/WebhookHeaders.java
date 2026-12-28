package app.mizan.platform.webhooks;

/**
 * The headers of a signed webhook delivery (lower-case, as {@link WebhookIntake#receive} expects them).
 *
 * <ul>
 *   <li>{@value #HMAC}: base64 HMAC-SHA256, keyed with the connector's secret, of
 *       {@code <timestamp>\n<event id>\n<topic>\n} followed by the raw body (the header values exactly as sent);</li>
 *   <li>{@value #TIMESTAMP}: when the provider sent it, in Unix epoch seconds; refused when more than
 *       {@code app.webhooks.timestamp-tolerance} (5 minutes) away from the server's real time;</li>
 *   <li>{@value #EVENT_ID}: the provider's event id, the deduplication key per connector;</li>
 *   <li>{@value #TOPIC}: the provider's topic, e.g. {@code orders/create}.</li>
 * </ul>
 *
 * <p>{@link Connectors#sign} produces these headers for a body.
 */
public final class WebhookHeaders {

    public static final String HMAC = "x-mizan-hmac-sha256";
    public static final String TIMESTAMP = "x-mizan-timestamp";
    public static final String EVENT_ID = "x-mizan-event-id";
    public static final String TOPIC = "x-mizan-topic";

    private WebhookHeaders() {
    }
}
