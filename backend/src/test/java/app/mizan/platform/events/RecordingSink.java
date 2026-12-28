package app.mizan.platform.events;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import org.awaitility.Awaitility;

/** An {@link EventSink} that records what a client would receive. Thread-safe. */
public class RecordingSink implements EventSink {

    /** One received frame: an event, or a comment when {@code name} is null. */
    public record Frame(String name, String data) {

        public boolean isComment() {
            return name == null;
        }
    }

    private final List<Frame> frames = new ArrayList<>();
    private volatile boolean completed;
    private volatile boolean failing;
    private volatile CountDownLatch gate;

    @Override
    public void send(String eventName, String data) throws IOException {
        awaitGate();
        if (failing) {
            throw new IOException("Broken pipe");
        }
        synchronized (frames) {
            frames.add(new Frame(eventName, data));
        }
    }

    @Override
    public void sendComment(String comment) throws IOException {
        if (failing) {
            throw new IOException("Broken pipe");
        }
        synchronized (frames) {
            frames.add(new Frame(null, comment));
        }
    }

    @Override
    public void complete() {
        completed = true;
    }

    /** Every later send fails like a disconnected client. */
    public void failSends() {
        failing = true;
    }

    /** Blocks sends until {@link #open()}, like a client that stopped reading. */
    public void block() {
        gate = new CountDownLatch(1);
    }

    public void open() {
        CountDownLatch current = gate;
        if (current != null) {
            current.countDown();
        }
    }

    public boolean isCompleted() {
        return completed;
    }

    public List<Frame> frames() {
        synchronized (frames) {
            return List.copyOf(frames);
        }
    }

    public List<Frame> events() {
        return frames().stream().filter(f -> !f.isComment()).toList();
    }

    public List<String> eventNames() {
        return events().stream().map(Frame::name).toList();
    }

    /** Waits until an event matching {@code condition} has been received and returns it. */
    public Frame awaitEvent(Predicate<Frame> condition) {
        Awaitility.await().atMost(Duration.ofSeconds(10)).pollInterval(Duration.ofMillis(10))
                .until(() -> events().stream().anyMatch(condition));
        return events().stream().filter(condition).findFirst().orElseThrow();
    }

    public Frame awaitEvent(String name) {
        return awaitEvent(frame -> name.equals(frame.name()));
    }

    /** The events received so far, after the initial snapshot and {@code ready} frames. */
    public List<Frame> liveEvents() {
        List<Frame> events = events();
        List<Frame> live = new ArrayList<>();
        boolean ready = false;
        for (Frame frame : events) {
            if (ready) {
                live.add(frame);
            } else if (EventHub.READY_EVENT.equals(frame.name())) {
                ready = true;
            }
        }
        return live;
    }

    private void awaitGate() throws IOException {
        CountDownLatch current = gate;
        if (current != null) {
            try {
                if (!current.await(30, TimeUnit.SECONDS)) {
                    throw new IOException("Client never resumed reading");
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("Interrupted", e);
            }
        }
    }
}
