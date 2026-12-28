package app.mizan.platform.money;

import java.util.UUID;

/**
 * SPI behind {@link BalanceGuards} (r2a 2.2 [D10], r2-integration 3.2): a module that keeps a guarded balance
 * implements it for one key prefix (banking: {@code CASHBOX:}). {@link #move} runs in the caller's transaction, locks
 * the balance row and refuses a negative result (banking: 409 {@code insufficient_cash}).
 */
public interface BalanceGuardProvider {

    /** The key prefix, e.g. {@code CASHBOX:}. */
    String prefix();

    /** Moves the balance by {@code deltaMinor} and returns the new balance in minor units. */
    long move(UUID entityId, String key, long deltaMinor, String currency, String reference);

    /** The current balance in minor units. */
    long balance(UUID entityId, String key);
}
