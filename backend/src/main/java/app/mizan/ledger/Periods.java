package app.mizan.ledger;

import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;

/**
 * The R2b period transitions (r2b 7.1), the only writer of SOFT_CLOSED, CLOSED (for REGULAR periods) and REOPENED.
 * Each transition runs in the caller's transaction and takes, in this order, the close lock
 * {@code pg_advisory_xact_lock(hashtextextended('close:' || entity_id, 0))}, the entity's numbering lock (exclusive) and
 * {@code FOR UPDATE} on the period row; it compares the expected version (412 {@code stale_version}), checks the R1
 * machine (409 {@code period_transition_refused}), writes the status columns, bumps the version and audits
 * {@code period.*}. Close-task preconditions belong to the caller (close module).
 */
public interface Periods {

    /** A period as the close module sees it. */
    record PeriodView(UUID id, UUID entityId, String code, PeriodKind kind, PeriodStatus status, LocalDate startDate,
            LocalDate endDate, int version, int closeCount) {
    }

    /** The result of a close: the period after it and whether frozen balances were recomputed (a re-close). */
    record Closed(PeriodView period, int balanceRows, boolean recomputed) {
    }

    Optional<PeriodView> find(UUID periodId);

    /**
     * OPEN -> SOFT_CLOSED. Refused with 409 {@code earlier_period_not_closed} when an earlier REGULAR period of the
     * entity is not CLOSED. Makes sure the next month exists ({@link #ensureThrough}).
     */
    PeriodView softClose(UUID periodId, int expectedVersion, UUID actorId, String reason);

    /**
     * SOFT_CLOSED or REOPENED -> CLOSED: numbers the entity's journals first, then freezes {@code period_balance}
     * (deleted and recomputed for a re-close). 409 {@code earlier_period_not_closed} as above.
     */
    Closed close(UUID periodId, int expectedVersion, UUID actorId, String reason);

    /**
     * The checks of a reopen request, in order: 409 {@code not_latest_closed} unless the period is the entity's latest
     * CLOSED REGULAR period, then 409 {@code opening_period} for the OPENING period.
     */
    void checkReopenable(UUID periodId);

    /** CLOSED -> REOPENED (after the PERIOD_REOPEN approval): {@link #checkReopenable}, then {@code reopened_at/by}. */
    PeriodView reopen(UUID periodId, int expectedVersion, UUID actorId, String reason);

    /** Inserts the missing REGULAR months of the entity through the month of {@code date} (OPEN, audited). */
    void ensureThrough(UUID entityId, LocalDate date);
}
