package app.mizan.platform.money;

import java.time.LocalDate;
import java.util.OptionalLong;
import java.util.UUID;

/**
 * Amounts in an entity's functional currency, the currency of approval levels, auto-approval ceilings and grant caps.
 * The ledger implements it from its exchange rates.
 */
public interface FunctionalAmounts {

    /** {@code amountMinor} at the latest SPOT rate on or before {@code on}; empty when no rate is recorded. */
    OptionalLong convert(UUID entityId, long amountMinor, String currency, LocalDate on);

    /**
     * The amount to compare with a limit. Without a rate it is {@link Long#MAX_VALUE}: every approval level applies,
     * nothing is auto-approved and every cap is exceeded.
     */
    default long capAmount(UUID entityId, long amountMinor, String currency, LocalDate on) {
        return convert(entityId, amountMinor, currency, on).orElse(Long.MAX_VALUE);
    }
}
