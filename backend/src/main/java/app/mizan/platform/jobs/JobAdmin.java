package app.mizan.platform.jobs;

import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.tenancy.TenantContext;
import app.mizan.platform.web.DomainException;
import app.mizan.platform.web.PageResponse;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Read and repair operations behind {@code /api/admin/jobs}, always limited to the caller's tenant. */
@Service
class JobAdmin {

    private final JobStore store;
    private final JobRunner runner;
    private final AuditLog auditLog;

    JobAdmin(JobStore store, JobRunner runner, AuditLog auditLog) {
        this.store = store;
        this.runner = runner;
        this.auditLog = auditLog;
    }

    @Transactional(readOnly = true)
    public PageResponse<JobDto> page(JobStatus status, String type, int page, int size) {
        return store.page(TenantContext.require(), status, type, page, size);
    }

    @Transactional(readOnly = true)
    public Map<JobStatus, Long> stats() {
        return store.countByStatus(TenantContext.require());
    }

    @Transactional
    public JobDto retry(UUID jobId) {
        UUID tenantId = TenantContext.require();
        JobDto job = store.find(tenantId, jobId).orElseThrow(() -> DomainException.notFound("Job", jobId));
        if (!store.retryDead(tenantId, jobId)) {
            throw DomainException.conflict("job_not_dead",
                    "Only DEAD jobs can be retried; job " + jobId + " is " + job.status());
        }
        auditLog.record("job.retry", "job", jobId.toString(), "Retried dead job " + job.type(),
                Map.of("type", job.type(), "previousAttempts", job.attempts()));
        runner.wakeUp();
        return store.find(tenantId, jobId).orElseThrow();
    }
}
