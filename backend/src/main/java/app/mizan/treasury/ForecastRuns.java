package app.mizan.treasury;

import java.time.LocalDate;
import java.util.UUID;

/**
 * Public API of treasury (r2c 5, r2-integration 4.5): queues stored forecast runs. Each call inserts one QUEUED
 * {@code treasury.forecast_run} row (unique per entity, kind and date: a repeated call returns the existing run and
 * enqueues nothing) and enqueues {@code treasury.run-forecast} in the caller's transaction. Call it with the tenant and
 * the entity bound (seed builder, R3).
 */
public interface ForecastRuns {

    /** A BACKTEST run as of a past Sunday (open items rebuilt with {@code ledger.fn_open_items_as_of}). */
    UUID queueBacktest(UUID entityId, LocalDate sunday);

    /** A weekly SNAPSHOT run as of {@code asOf} (the clock listener uses it; the seed builder for 2 Dec). */
    UUID queueSnapshot(UUID entityId, LocalDate asOf);
}
