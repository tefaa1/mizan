package app.mizan.platform.audit;

import java.time.Instant;

/** r2b 6.6: the audit hash chain of the tenant, from {@code platform_audit_chain_verify()}. */
public record AuditChainStatus(long chainedCount, long verifiedThroughSeq, Long firstBrokenSeq, boolean intact,
        long unchainedCount, Instant oldestUnchainedAt, long lagSeconds, Instant checkedAt) {
}
