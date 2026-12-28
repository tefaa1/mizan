package app.mizan.ledger.internal;

import app.mizan.ledger.JournalKind;
import app.mizan.ledger.LedgerJobs;
import app.mizan.ledger.LedgerReposts;
import app.mizan.platform.jobs.JobQueue;
import app.mizan.platform.tenancy.TenantContext;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** {@link LedgerReposts}. */
@Service
class JdbcLedgerReposts implements LedgerReposts {

    private final JdbcClient jdbc;
    private final PostingService posting;
    private final JobQueue jobs;

    JdbcLedgerReposts(JdbcClient jdbc, PostingService posting, JobQueue jobs) {
        this.jdbc = jdbc;
        this.posting = posting;
        this.jobs = jobs;
    }

    private record Live(UUID eventId, UUID journalId, LocalDate documentDate, String periodStatus, UUID rulesetId) {
    }

    @Override
    @Transactional
    public Result repostBatch(UUID entityId, UUID periodId, UUID rulesetId, LocalDate effectiveFrom, int limit) {
        UUID tenantId = TenantContext.require();
        jdbc.sql("select 1 from pg_advisory_xact_lock_shared(hashtextextended(:name, 0))")
                .param("name", LedgerJobs.postEventsLockName(tenantId)).query(Integer.class).single();
        jdbc.sql("select 1 from pg_advisory_xact_lock_shared(hashtextextended(:name, 0))")
                .param("name", LedgerJobs.numberJournalsLockName(entityId)).query(Integer.class).single();
        List<Live> live = jdbc.sql("""
                        select e.id as event_id, j.id as journal_id, j.document_date, fp.status, j.ruleset_id
                        from ledger.business_event e
                        join lateral (select * from ledger.journal j
                                      where j.business_event_id = e.id
                                      order by j.generation desc limit 1) j on true
                        join ledger.fiscal_period fp on fp.id = j.period_id
                        where e.entity_id = :entity and e.status = 'POSTED' and e.document_date >= :from
                          and j.period_id = :period and j.kind <> 'REVERSAL'
                          and not exists (select 1 from ledger.journal r where r.reverses_journal_id = j.id)
                          and j.ruleset_id is distinct from :ruleset
                        order by e.created_at, e.id
                        limit :limit
                        for update of e
                        """)
                .param("entity", entityId).param("from", effectiveFrom).param("period", periodId)
                .param("ruleset", rulesetId).param("limit", limit)
                .query((rs, n) -> new Live(rs.getObject("event_id", UUID.class), rs.getObject("journal_id", UUID.class),
                        rs.getObject("document_date", LocalDate.class), rs.getString("status"),
                        rs.getObject("ruleset_id", UUID.class)))
                .list();
        int skipped = 0;
        PostingService.Batch batch = posting.batch(tenantId);
        Map<UUID, PostingService.Item> items = new java.util.LinkedHashMap<>();
        for (Live l : live) {
            if (!"OPEN".equals(l.periodStatus())) {
                skipped++;
                continue;
            }
            PostingService.Header header = new PostingService.Header(entityId, JournalKind.REVERSAL, "postingrules",
                    "repost", l.eventId(), null, null, null, null, "repost",
                    posting.reversalDescription(l.journalId(), "repost under ruleset " + rulesetId),
                    l.documentDate(), false, null);
            items.put(l.eventId(), batch.addReversal(header, l.journalId()));
        }
        batch.write();
        int reposted = 0;
        int failed = 0;
        for (Map.Entry<UUID, PostingService.Item> e : items.entrySet()) {
            if (e.getValue().failure().isPresent()) {
                failed++;
                continue;
            }
            jdbc.sql("update ledger.business_event set status = 'PENDING', attempts = 0, last_error = null, posted_at = null "
                    + "where id = :id").param("id", e.getKey()).update();
            reposted++;
        }
        if (reposted > 0) {
            jobs.enqueueOnce(LedgerJobs.POST_EVENTS, tenantId.toString(), Map.of());
        }
        return new Result(reposted, 0, skipped, failed);
    }
}
