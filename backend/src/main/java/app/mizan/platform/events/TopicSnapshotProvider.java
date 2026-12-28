package app.mizan.platform.events;

/**
 * Supplies the current state of a topic to a client that just subscribed, so it never has to replay history
 * (there is no Last-Event-ID replay). Implementations are Spring beans; the hub calls them once per new subscription,
 * with the subscriber's tenant bound in {@code TenantContext} and inside a read-only transaction, before any live event
 * of the subscription is sent.
 */
public interface TopicSnapshotProvider {

    /** The topic this provider describes, e.g. {@code orders}. */
    String topic();

    /** SSE event name of the snapshot; defaults to {@code <topic>.snapshot}. */
    default String eventName() {
        return topic() + ".snapshot";
    }

    /** The snapshot payload (serialized as JSON), or {@code null} to send nothing. */
    Object snapshot();
}
