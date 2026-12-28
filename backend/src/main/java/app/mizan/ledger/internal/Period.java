package app.mizan.ledger.internal;

import app.mizan.ledger.PeriodKind;
import app.mizan.ledger.PeriodStatus;
import java.time.LocalDate;
import java.util.UUID;

/** A fiscal period as the router sees it. */
record Period(UUID id, String code, PeriodKind kind, PeriodStatus status, LocalDate startDate, LocalDate endDate,
        int fiscalYear) {

    boolean contains(LocalDate date) {
        return !date.isBefore(startDate) && !date.isAfter(endDate);
    }

    boolean acceptsEvents() {
        return status.acceptsEventPostings();
    }
}
