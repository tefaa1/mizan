package app.mizan.banking.internal;

import app.mizan.banking.AutoMatchJob;
import app.mizan.banking.BankingJobs;
import app.mizan.platform.jobs.JobQueue;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Re-match triggers (docs/spec/banking.md 6.3): clears the engine marker of the UNMATCHED lines of the entity's ACTIVE
 * accounts and wakes one auto-match run per account.
 */
@Component
class Rematch {

    private final JdbcClient jdbc;
    private final JobQueue jobs;

    Rematch(JdbcClient jdbc, JobQueue jobs) {
        this.jdbc = jdbc;
        this.jobs = jobs;
    }

    /** Every ACTIVE account of the entity (null = every entity in scope) with UNMATCHED lines; returns the accounts. */
    List<UUID> entity(UUID entityId) {
        List<AutoMatchJob> accounts = jdbc.sql("""
                        select m.entity_id, m.id from banking.money_account m
                        where m.state = 'ACTIVE' and (cast(:e as uuid) is null or m.entity_id = :e)
                          and exists (select 1 from banking.bank_line l
                                      where l.money_account_id = m.id and l.state = 'UNMATCHED')
                        order by m.code, m.id
                        """)
                .param("e", entityId)
                .query((rs, n) -> new AutoMatchJob(rs.getObject("entity_id", UUID.class), rs.getObject("id", UUID.class)))
                .list();
        for (AutoMatchJob job : accounts) {
            jdbc.sql("""
                            update banking.bank_line set auto_match_at = null
                            where money_account_id = :a and state = 'UNMATCHED' and auto_match_at is not null
                            """)
                    .param("a", job.moneyAccountId())
                    .update();
            jobs.enqueueOnce(BankingJobs.AUTO_MATCH, job.dedupeKey(), job);
        }
        return accounts.stream().map(AutoMatchJob::moneyAccountId).toList();
    }
}
