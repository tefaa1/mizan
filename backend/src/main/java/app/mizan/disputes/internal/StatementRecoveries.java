package app.mizan.disputes.internal;

import app.mizan.disputes.ExceptionState;
import app.mizan.disputes.StatementRecovery;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.jobs.JobHandler;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code disputes.record-statement-recovery} (r2c 5.4, 7.3): a CHARGEBACK_REVERSAL or a gateway fee refund on a payout
 * statement recovers the exception with that evidence key. OPEN -> RECOVERED directly; IN_CLAIM (or ACCEPTED/PARTIAL)
 * -> RECOVERED with a recovery row of kind STATEMENT_ADJUSTMENT, {@code posted_by} STATEMENT (the statement's own
 * event already posted the money, so no ClaimRecovered follows), allocated to the exception. Idempotent: a recovered
 * exception, or a recovery already recorded for the statement line, is skipped.
 */
@Component
class StatementRecoveries implements JobHandler {

    static final String TYPE = "disputes.record-statement-recovery";
    static final String AUDIT = "exception.recovered_by_statement";

    private static final Logger log = LoggerFactory.getLogger(StatementRecoveries.class);

    private final DisputesStore store;
    private final Support support;
    private final JsonMapper json;

    StatementRecoveries(DisputesStore store, Support support, JsonMapper json) {
        this.store = store;
        this.support = support;
        this.json = json;
    }

    @Override
    public String type() {
        return TYPE;
    }

    @Override
    @Transactional
    public void handle(JsonNode payload) {
        record(json.treeToValue(payload, StatementRecovery.class));
    }

    /** Returns true when the exception moved to RECOVERED. */
    @Transactional
    boolean record(StatementRecovery r) {
        List<Map<String, Object>> found = store.jdbc().sql("""
                        select id, state, claimable_minor, recovered_minor, provider_party_id
                        from disputes.exception_item
                        where entity_id = :e and evidence_key = :key
                        for update
                        """)
                .param("e", r.entityId()).param("key", r.evidenceKey()).query().listOfRows();
        if (found.isEmpty()) {
            log.info("No exception {} to recover from statement line {}", r.evidenceKey(), r.statementLineId());
            return false;
        }
        Map<String, Object> e = found.getFirst();
        UUID id = (UUID) e.get("id");
        ExceptionState from = ExceptionState.valueOf((String) e.get("state"));
        if (from != ExceptionState.OPEN && from != ExceptionState.IN_CLAIM && from != ExceptionState.ACCEPTED
                && from != ExceptionState.PARTIAL) {
            log.info("Exception {} is {}: statement recovery skipped", r.evidenceKey(), from);
            return false;
        }
        long amount = Math.min(r.amountMinor(), ((Number) e.get("claimable_minor")).longValue()
                - ((Number) e.get("recovered_minor")).longValue());
        if (from != ExceptionState.OPEN && amount > 0) {
            UUID claimId = store.jdbc().sql("""
                            select cl.claim_id from disputes.claim_line cl
                            where cl.exception_id = :x and cl.released is null
                            order by cl.created_at desc limit 1
                            """)
                    .param("x", id).query(UUID.class).optional().orElse(null);
            if (claimId != null) {
                UUID recovery = Ids.newId();
                String doc = "STMT-" + r.statementLineId().toString().replace("-", "").substring(0, 20);
                store.jdbc().sql("""
                                insert into disputes.recovery (id, tenant_id, entity_id, claim_id, provider_party_id,
                                    kind, state, document_number, document_date, currency, net_minor, vat_minor,
                                    amount_minor, receivable_key, statement_id, statement_line_id, recorded_on,
                                    posted_by, note)
                                select :id, x.tenant_id, x.entity_id, :claim, x.provider_party_id,
                                       'STATEMENT_ADJUSTMENT', 'ALLOCATED', :doc, :date, x.currency, :amount, 0,
                                       :amount, x.evidence_key, :statement, :line, :today, 'STATEMENT',
                                       'Recovered on a provider statement'
                                from disputes.exception_item x where x.id = :x
                                """)
                        .param("id", recovery).param("claim", claimId).param("doc", doc)
                        .param("date", r.documentDate()).param("amount", amount).param("statement", r.statementId())
                        .param("line", r.statementLineId()).param("today", support.today()).param("x", id)
                        .update();
                store.jdbc().sql("""
                                insert into disputes.recovery_allocation (id, tenant_id, entity_id, recovery_id,
                                    claim_id, exception_id, amount_minor, vat_minor, allocated_on)
                                select :id, x.tenant_id, x.entity_id, :recovery, :claim, x.id, :amount, 0, :today
                                from disputes.exception_item x where x.id = :x
                                """)
                        .param("id", Ids.newId()).param("recovery", recovery).param("claim", claimId)
                        .param("amount", amount).param("today", support.today()).param("x", id)
                        .update();
            }
        }
        store.jdbc().sql("""
                        update disputes.exception_item
                        set state = 'RECOVERED', recovered_on = :today, version = version + 1, updated_at = :now
                        where id = :id
                        """)
                .param("today", support.today()).param("now", store.now()).param("id", id).update();
        Map<String, Object> data = new LinkedHashMap<>(Support.transition(from, ExceptionState.RECOVERED));
        data.put("statementLineId", r.statementLineId());
        data.put("amountMinor", r.amountMinor());
        support.auditRule(r.entityId(), AUDIT, "exception", id, "Recovered " + r.evidenceKey()
                + " on a provider statement", data);
        return true;
    }
}
