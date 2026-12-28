package app.mizan.platform.events;

import java.io.IOException;

/**
 * Where a subscription's events go. In production an {@code SseEmitter}; tests plug in a recording sink. All methods
 * are called from the subscription's single sender thread, never concurrently.
 */
public interface EventSink {

    /** Sends one event; {@code data} is a JSON document. Throws when the client is gone. */
    void send(String eventName, String data) throws IOException;

    /** Sends an SSE comment line (used for heartbeats). Throws when the client is gone. */
    void sendComment(String comment) throws IOException;

    /** Ends the stream normally. Must not throw. */
    void complete();
}
