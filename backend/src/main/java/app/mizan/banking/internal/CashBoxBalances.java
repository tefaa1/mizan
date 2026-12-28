package app.mizan.banking.internal;

import app.mizan.platform.money.BalanceGuardProvider;
import app.mizan.platform.web.DomainException;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Banking's side of the platform balance guards (r2a 2.2, 2.7 [D10]): keys {@code CASHBOX:{moneyAccountCode}}. A move
 * updates {@code banking.money_account.cash_balance_minor} in the caller's transaction (row lock); the CHECK
 * {@code money_account_cash_non_negative} refuses an overdraw, answered 409 {@code insufficient_cash}. The method
 * implements the platform SPI {@code BalanceGuardProvider}; callers go through {@code platform.money.BalanceGuards}.
 */
@Component
public class CashBoxBalances implements BalanceGuardProvider {

    public static final String PREFIX = "CASHBOX:";

    private final JdbcClient jdbc;

    CashBoxBalances(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public String prefix() {
        return PREFIX;
    }

    /** Moves the cash box by {@code deltaMinor}; returns the new balance. */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public long move(UUID entityId, String key, long deltaMinor, String currency, String reference) {
        String code = code(key);
        Long current = jdbc.sql("""
                        select cash_balance_minor from banking.money_account
                        where entity_id = :e and code = :code and kind = 'CASH_BOX' and currency = :currency
                        for update
                        """)
                .param("e", entityId).param("code", code).param("currency", currency)
                .query(Long.class).optional()
                .orElseThrow(() -> new DomainException("cash_box_not_found", "No " + currency + " cash box " + code
                        + " in this entity.", HttpStatus.UNPROCESSABLE_ENTITY));
        if (current + deltaMinor < 0) {
            throw new DomainException(java.net.URI.create("/problems/insufficient-cash"), "insufficient_cash",
                    "The cash box " + code + " holds " + current + " but " + (-deltaMinor) + " was asked.",
                    HttpStatus.CONFLICT, Map.of("balanceMinor", current, "requestedMinor", -deltaMinor));
        }
        long balance = jdbc.sql("""
                        update banking.money_account
                        set cash_balance_minor = cash_balance_minor + :delta, version = version + 1
                        where entity_id = :e and code = :code and kind = 'CASH_BOX'
                        returning cash_balance_minor
                        """)
                .param("delta", deltaMinor).param("e", entityId).param("code", code)
                .query(Long.class).single();
        return balance;
    }

    /** The cash on hand of the box. */
    @Override
    @Transactional(readOnly = true)
    public long balance(UUID entityId, String key) {
        return jdbc.sql("""
                        select cash_balance_minor from banking.money_account
                        where entity_id = :e and code = :code and kind = 'CASH_BOX'
                        """)
                .param("e", entityId).param("code", code(key))
                .query(Long.class).optional().orElse(0L);
    }

    static String key(String moneyAccountCode) {
        return PREFIX + moneyAccountCode;
    }

    private static String code(String key) {
        if (key == null || !key.startsWith(PREFIX) || key.length() <= PREFIX.length()) {
            throw new IllegalArgumentException("Not a cash-box key: " + key);
        }
        return key.substring(PREFIX.length());
    }
}
