package app.mizan.ledger.internal;

import app.mizan.ledger.PeriodKind;
import app.mizan.platform.time.ClockAdvanceListener;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Opens the REGULAR months the demo clock moved into (docs/spec/ledger.md 9.5 step 2 ahead of time), for every
 * entity whose books are installed. Idempotent ({@code on conflict do nothing}).
 */
@Component
class LedgerClockListener implements ClockAdvanceListener {

    private final JdbcClient jdbc;
    private final PostingService posting;

    LedgerClockListener(JdbcClient jdbc, PostingService posting) {
        this.jdbc = jdbc;
        this.posting = posting;
    }

    @Override
    public void onAdvanced(UUID tenantId, LocalDate from, LocalDate to) {
        List<UUID> entities = jdbc.sql("""
                        select distinct entity_id from ledger.fiscal_period where tenant_id = :tenant and kind = :kind
                        """)
                .param("tenant", tenantId).param("kind", PeriodKind.REGULAR.name())
                .query(UUID.class).list();
        for (UUID entity : entities) {
            LocalDate lastEnd = jdbc.sql("""
                            select max(end_date) from ledger.fiscal_period where entity_id = :entity and kind = :kind
                            """)
                    .param("entity", entity).param("kind", PeriodKind.REGULAR.name())
                    .query(LocalDate.class).single();
            for (YearMonth m = YearMonth.from(lastEnd).plusMonths(1); !m.isAfter(YearMonth.from(to));
                    m = m.plusMonths(1)) {
                posting.createPeriod(entity, m);
            }
        }
    }
}
