package app.mizan.ai;

/** A personal value at {@code [start, end)} of the scanned text; the value itself is never carried. */
public record PiiFinding(PiiKind kind, int start, int end) {
}
