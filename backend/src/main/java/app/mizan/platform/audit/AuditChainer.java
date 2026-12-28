package app.mizan.platform.audit;

import app.mizan.platform.jobs.JobHandler;
import app.mizan.platform.tenancy.EntityScope;
import app.mizan.platform.tenancy.TenantContext;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

/**
 * The audit hash chain (r2b 2.4, PRODUCT 8.3): every 5 seconds the scheduler chains the committed events of each tenant
 * returned by {@code platform_audit_unchained_tenants(100)} with {@code platform_audit_chain_batch(500)}, batch after
 * batch for at most 2 seconds per tenant. The database guard accepts only a correct chain. Job
 * {@code platform.audit-chain} ({@link AuditChainRun}) does the same for the bound tenant (seed builder). Deviation
 * D-PL4: the scheduler chains directly instead of enqueueing one job per tenant (no job rows every 5 seconds).
 */
@Component
public class AuditChainer implements JobHandler {

    public static final String JOB = "platform.audit-chain";
    private static final Logger log = LoggerFactory.getLogger(AuditChainer.class);
    private static final int BATCH = 500;

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;

    AuditChainer(JdbcClient jdbc, PlatformTransactionManager transactions) {
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(transactions);
    }

    @Override
    public String type() {
        return JOB;
    }

    @Override
    public void handle(JsonNode payload) {
        jdbc.sql("select platform_audit_chain_batch(:n)").param("n", 100_000).query(Integer.class).single();
    }

    @Scheduled(initialDelayString = "${app.audit.chain-initial-delay:20s}",
            fixedDelayString = "${app.audit.chain-interval:5s}")
    void tick() {
        try {
            List<UUID> tenants = tx.execute(status -> jdbc.sql("select * from platform_audit_unchained_tenants(100)")
                    .query(UUID.class).list());
            for (UUID tenant : tenants == null ? List.<UUID>of() : tenants) {
                chainTenant(tenant);
            }
        } catch (RuntimeException e) {
            log.warn("Audit chaining pass failed: {}", e.getMessage());
        }
    }

    /** Chains the tenant's committed events; returns how many. */
    public int chainTenant(UUID tenantId) {
        Instant until = Instant.now().plus(Duration.ofSeconds(2));
        int total = 0;
        while (Instant.now().isBefore(until)) {
            Integer n = callAll(tenantId, () -> tx.execute(status -> jdbc.sql("select platform_audit_chain_batch(:n)")
                    .param("n", BATCH).query(Integer.class).single()));
            total += n == null ? 0 : n;
            if (n == null || n < BATCH) {
                break;
            }
        }
        return total;
    }

    /** The chain status of the bound tenant. */
    public AuditChainStatus status() {
        TenantContext.require();
        return tx.execute(status -> jdbc.sql("select * from platform_audit_chain_verify()")
                .query((rs, row) -> {
                    long broken = rs.getLong("first_broken_seq");
                    Long firstBroken = rs.wasNull() ? null : broken;
                    Timestamp oldest = rs.getTimestamp("oldest_unchained_at");
                    Instant now = Instant.now();
                    return new AuditChainStatus(rs.getLong("chained_count"), rs.getLong("verified_through_seq"),
                            firstBroken, firstBroken == null, rs.getLong("unchained_count"),
                            oldest == null ? null : oldest.toInstant(),
                            oldest == null ? 0 : Math.max(0, Duration.between(oldest.toInstant(), now).toSeconds()),
                            now);
                })
                .single());
    }

    private static <T> T callAll(UUID tenantId, java.util.concurrent.Callable<T> work) {
        try {
            return EntityScope.callWithAll(tenantId, work);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
