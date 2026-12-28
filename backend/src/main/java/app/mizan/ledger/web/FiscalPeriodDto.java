package app.mizan.ledger.web;

import app.mizan.ledger.PeriodKind;
import app.mizan.ledger.PeriodStatus;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/** One fiscal period: {@code OPENING} or {@code yyyy-mm}; {@code closedAt} is the latest close (wall-clock time). */
public record FiscalPeriodDto(
        UUID id,
        String code,
        PeriodKind kind,
        int fiscalYear,
        LocalDate startDate,
        LocalDate endDate,
        PeriodStatus status,
        Instant closedAt,
        int closeCount,
        int version) {
}
