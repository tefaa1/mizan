package app.mizan.commerce;

import java.util.Optional;
import java.util.UUID;

/** The decrypted payee of a TRANSFER customer refund, for one payment file (r2a 5.6; payables only). */
public interface RefundPayees {

    /** Empty when the refund has no payee. */
    Optional<RefundPayee> payee(UUID refundId);

    /** A refund payee in clear. */
    record RefundPayee(String name, String account, String bic) {
    }
}
