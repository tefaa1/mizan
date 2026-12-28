package app.mizan.platform.web;

import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.SequenceInputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

/**
 * A request whose body was read up front, so the idempotency check can fingerprint it before the handler reads it
 * again ({@link IdempotencyFilter}). When the body was longer than the filter reads, the rest still follows from the
 * original stream, and {@link #body()} is null (too large to fingerprint).
 */
final class CachedBodyRequest extends HttpServletRequestWrapper {

    private final byte[] head;
    private final InputStream rest;
    private boolean streamOpened;

    /** A request whose whole body is {@code body}. */
    CachedBodyRequest(HttpServletRequest request, byte[] body) {
        this(request, body, null);
    }

    /** A request whose body starts with {@code head}, read already, and continues with {@code rest}. */
    CachedBodyRequest(HttpServletRequest request, byte[] head, InputStream rest) {
        super(request);
        this.head = head;
        this.rest = rest;
    }

    /** The complete body, or null when it was too large to cache. */
    byte[] body() {
        return rest == null ? head : null;
    }

    @Override
    public ServletInputStream getInputStream() {
        if (rest != null && streamOpened) {
            throw new IllegalStateException("The body of this request can be read only once");
        }
        streamOpened = true;
        InputStream in = rest == null ? new ByteArrayInputStream(head)
                : new SequenceInputStream(new ByteArrayInputStream(head), rest);
        return new ServletInputStream() {
            private boolean finished;

            @Override
            public boolean isFinished() {
                return finished;
            }

            @Override
            public boolean isReady() {
                return true;
            }

            @Override
            public void setReadListener(ReadListener listener) {
                throw new UnsupportedOperationException("Asynchronous reads of a cached body are not supported");
            }

            @Override
            public int read() throws IOException {
                int b = in.read();
                finished = b < 0;
                return b;
            }

            @Override
            public int read(byte[] buffer, int offset, int length) throws IOException {
                int n = in.read(buffer, offset, length);
                finished = n < 0;
                return n;
            }
        };
    }

    @Override
    public BufferedReader getReader() throws IOException {
        String encoding = getCharacterEncoding();
        Charset charset = encoding == null ? StandardCharsets.UTF_8 : Charset.forName(encoding);
        return new BufferedReader(new InputStreamReader(getInputStream(), charset));
    }

    @Override
    public int getContentLength() {
        return rest == null ? head.length : super.getContentLength();
    }

    @Override
    public long getContentLengthLong() {
        return rest == null ? head.length : super.getContentLengthLong();
    }
}
