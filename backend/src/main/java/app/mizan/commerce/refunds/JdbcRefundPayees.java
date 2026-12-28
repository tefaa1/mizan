package app.mizan.commerce.refunds;

import app.mizan.commerce.RefundPayees;
import app.mizan.commerce.pii.PiiCipher;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Decrypts a refund payee with the commerce PII cipher (fields refund_payee_name and refund_payee_account). */
@Component
class JdbcRefundPayees implements RefundPayees {

    private final JdbcClient jdbc;
    private final PiiCipher cipher;

    JdbcRefundPayees(JdbcClient jdbc, PiiCipher cipher) {
        this.jdbc = jdbc;
        this.cipher = cipher;
    }

    @Override
    public Optional<RefundPayee> payee(UUID refundId) {
        return jdbc.sql("""
                        select payee_name_ciphertext, payee_account_ciphertext, payee_bic
                        from commerce.customer_refund where id = :id and payee_account_ciphertext is not null""")
                .param("id", refundId)
                .query((rs, n) -> {
                    byte[] name = rs.getBytes(1);
                    return new RefundPayee(name == null ? null : cipher.decrypt(RefundService.PAYEE_NAME_FIELD, name),
                            cipher.decrypt(RefundService.PAYEE_ACCOUNT_FIELD, rs.getBytes(2)), rs.getString(3));
                })
                .optional();
    }
}
