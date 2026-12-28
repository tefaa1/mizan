package app.mizan.ledger.internal;

import app.mizan.ledger.LedgerJobs;
import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.jobs.JobHandler;
import app.mizan.platform.time.AppClock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * Job {@code ledger.number-journals} (docs/spec/ledger.md 10.1, ADR-011): under the entity's exclusive numbering lock
 * (posting transactions hold it shared), assigns gapless numbers to the entity's unnumbered journals.
 */
@Component
class NumberJournalsHandler implements JobHandler {

    private final JdbcClient jdbc;
    private final AppClock clock;
    private final AuditLog audit;

    NumberJournalsHandler(JdbcClient jdbc, AppClock clock, AuditLog audit) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.audit = audit;
    }

    @Override
    public String type() {
        return LedgerJobs.NUMBER_JOURNALS;
    }

    @Override
    public void handle(JsonNode payload) {
        UUID entityId = UUID.fromString(payload.path("entityId").asString());
        number(entityId);
    }

    /** Numbers the entity's unnumbered journals; returns how many. */
    int number(UUID entityId) {
        jdbc.sql("select 1 from pg_advisory_xact_lock(hashtextextended(:name, 0))")
                .param("name", LedgerJobs.numberJournalsLockName(entityId))
                .query().singleRow();
        OffsetDateTime now = OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        int count = jdbc.sql("select ledger.fn_number_journals(:entity, :now)")
                .param("entity", entityId)
                .param("now", now)
                .query(Integer.class).single();
        if (count > 0) {
            Map<String, Object> range = jdbc.sql("""
                            select min(number) as first_number, max(number) as last_number
                            from ledger.journal where entity_id = :entity and numbered_at = :now
                            """)
                    .param("entity", entityId).param("now", now)
                    .query().singleRow();
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("entityId", entityId.toString());
            data.put("count", count);
            data.put("firstNumber", range.get("first_number"));
            data.put("lastNumber", range.get("last_number"));
            audit.recordForEntity(entityId, "ledger.journals_numbered", "legal_entity", entityId.toString(),
                    "Numbered " + count + " journals", data);
        }
        return count;
    }
}
