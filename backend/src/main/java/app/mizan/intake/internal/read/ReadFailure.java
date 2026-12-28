package app.mizan.intake.internal.read;

import app.mizan.intake.internal.RejectReason;
import java.util.Objects;

/**
 * A file that cannot be read: UNSUPPORTED_FORMAT (not CSV, XLSX or MT940; legacy XLS; a corrupt container) or
 * UNSAFE_CONTENT (zip bomb, DOCTYPE, macros, past the row, column or cell caps). The scan turns it into a REJECTED file.
 */
public class ReadFailure extends RuntimeException {

    private final RejectReason reason;

    public ReadFailure(RejectReason reason, String detail) {
        super(detail);
        this.reason = Objects.requireNonNull(reason, "reason");
    }

    public ReadFailure(RejectReason reason, String detail, Throwable cause) {
        super(detail, cause);
        this.reason = Objects.requireNonNull(reason, "reason");
    }

    public RejectReason reason() {
        return reason;
    }

    static ReadFailure unsafe(String detail) {
        return new ReadFailure(RejectReason.UNSAFE_CONTENT, detail);
    }

    static ReadFailure unsupported(String detail) {
        return new ReadFailure(RejectReason.UNSUPPORTED_FORMAT, detail);
    }
}
