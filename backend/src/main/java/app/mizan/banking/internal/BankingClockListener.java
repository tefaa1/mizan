package app.mizan.banking.internal;

import app.mizan.platform.time.ClockAdvanceListener;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Business days moved, so date windows widened (docs/spec/banking.md 6.3): every account of the tenant with UNMATCHED
 * lines gets its lines re-attempted. Idempotent (clears markers, enqueues once per account).
 */
@Component
class BankingClockListener implements ClockAdvanceListener {

    private final Rematch rematch;

    BankingClockListener(Rematch rematch) {
        this.rematch = rematch;
    }

    @Override
    public void onAdvanced(UUID tenantId, LocalDate from, LocalDate to) {
        rematch.entity(null);
    }
}
