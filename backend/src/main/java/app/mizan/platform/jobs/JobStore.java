package app.mizan.platform.jobs;

import app.mizan.platform.ids.Ids;
import app.mizan.platform.web.PageResponse;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * SQL for the {@code work_item} table (Sanf's {@code job}). The table has no Row Level Security (workers claim jobs of
 * every tenant), so every tenant-facing query here filters by tenant explicitly.
 */
class JobStore {

    /**
     * A job claimed by a worker: everything needed to run it, and the lease token of this claim ({@code job.lease_id}).
     * Only the holder of the current lease can mark the attempt done or failed.
     */
    record ClaimedJob(UUID id, UUID tenantId, String type, String payload, int attempts, int maxAttempts,
            UUID leaseId) {
    }

    /** A RUNNING job whose lease expired, re-queued by {@link #recoverStale}. */
    record StaleJob(UUID id, String type, String lockedBy) {
    }

    /** What a failed attempt led to. */
    record FailureOutcome(JobStatus status, int attempts) {
    }

    private static final TypeReference<Map<String, Object>> MAP_OF_OBJECTS = new TypeReference<>() {
    };
    private static final int MAX_ERROR_LENGTH = 4000;

    private final JdbcClient jdbc;
    private final JsonMapper json;

    JobStore(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    UUID insert(UUID tenantId, String type, String payloadJson, Instant runAt, int maxAttempts) {
        UUID id = Ids.newId();
        jdbc.sql("""
                        insert into work_item (id, tenant_id, type, payload, status, max_attempts, run_at)
                        values (:id, :tenantId, :type, cast(:payload as jsonb), 'READY', :maxAttempts,
                                coalesce(:runAt, now()))
                        """)
                .param("id", id)
                .param("tenantId", tenantId, Types.OTHER)
                .param("type", type)
                .param("payload", payloadJson)
                .param("maxAttempts", maxAttempts)
                .param("runAt", runAt == null ? null : OffsetDateTime.ofInstant(runAt, ZoneOffset.UTC),
                        Types.TIMESTAMP_WITH_TIMEZONE)
                .update();
        return id;
    }

    boolean hasPending(String type, String dedupeKeyPrefix) {
        return jdbc.sql("""
                        select exists (select 1 from work_item where type = :type and status in ('READY', 'RUNNING')
                                       and starts_with(dedupe_key, :prefix))
                        """).param("type", type).param("prefix", dedupeKeyPrefix).query(Boolean.class).single();
    }

    /**
     * Inserts a job unless one with the same type and {@code dedupeKey} is READY or RUNNING (partial unique index
     * {@code work_item_dedupe_idx}). Empty when such a job exists. The key must already carry the tenant
     * ({@link JdbcJobQueue#scopedDedupeKey}), because the index spans tenants.
     */
    Optional<UUID> insertOnce(UUID tenantId, String type, String dedupeKey, String payloadJson, int maxAttempts) {
        return jdbc.sql("""
                        insert into work_item (id, tenant_id, type, payload, status, max_attempts, run_at, dedupe_key)
                        values (:id, :tenantId, :type, cast(:payload as jsonb), 'READY', :maxAttempts, now(),
                                :dedupeKey)
                        on conflict (type, dedupe_key) where status in ('READY', 'RUNNING') do nothing
                        returning id
                        """)
                .param("id", Ids.newId())
                .param("tenantId", tenantId, Types.OTHER)
                .param("type", type)
                .param("payload", payloadJson)
                .param("maxAttempts", maxAttempts)
                .param("dedupeKey", dedupeKey)
                .query(UUID.class)
                .optional();
    }

    /**
     * Atomically moves up to {@code limit} due READY jobs of the given types to RUNNING for {@code workerId}, each with
     * a fresh lease token. {@code SKIP LOCKED} lets any number of workers claim concurrently without ever claiming the
     * same job twice. {@code locked_by} only records who runs the job; the lease is the token, so a worker that
     * re-claims a job after its own stale attempt was recovered holds a new lease the stale attempt cannot use.
     */
    List<ClaimedJob> claim(String workerId, int limit, Collection<String> types) {
        if (types.isEmpty() || limit < 1) {
            return List.of();
        }
        return jdbc.sql("""
                        update work_item j
                        set status = 'RUNNING', locked_by = :workerId, locked_at = now(), lease_id = gen_random_uuid(),
                            updated_at = now()
                        where j.id in (select q.id
                                       from work_item q
                                       where q.status = 'READY' and q.run_at <= now() and q.type in (:types)
                                       order by q.run_at
                                       limit :limit
                                       for update skip locked)
                        returning j.id, j.tenant_id, j.type, j.payload::text as payload, j.attempts, j.max_attempts,
                                  j.lease_id
                        """)
                .param("workerId", workerId)
                .param("types", types)
                .param("limit", limit)
                .query((rs, n) -> new ClaimedJob(
                        rs.getObject("id", UUID.class),
                        rs.getObject("tenant_id", UUID.class),
                        rs.getString("type"),
                        rs.getString("payload"),
                        rs.getInt("attempts"),
                        rs.getInt("max_attempts"),
                        rs.getObject("lease_id", UUID.class)))
                .list();
    }

    /** Marks a claimed job DONE; false when {@code leaseId} is no longer the job's current lease. */
    boolean markDone(UUID jobId, UUID leaseId) {
        return jdbc.sql("""
                        update work_item set status = 'DONE', lease_id = null, updated_at = now()
                        where id = :id and status = 'RUNNING' and lease_id = :leaseId
                        """)
                .param("id", jobId)
                .param("leaseId", leaseId)
                .update() == 1;
    }

    /**
     * Records a failed attempt: back to READY after {@code retryDelay}, or DEAD when the attempts are used up.
     * Empty when {@code leaseId} is no longer the job's current lease. {@code error} is shown to the tenant's admins
     * (jobs page), so it must not carry exception messages or other internals.
     */
    Optional<FailureOutcome> markFailed(UUID jobId, UUID leaseId, String error, Duration retryDelay) {
        return jdbc.sql("""
                        update work_item
                        set attempts   = attempts + 1,
                            status     = case when attempts + 1 >= max_attempts then 'DEAD' else 'READY' end,
                            run_at     = case when attempts + 1 >= max_attempts then run_at
                                              else now() + make_interval(secs => :delaySeconds) end,
                            last_error = :error,
                            locked_by  = null,
                            locked_at  = null,
                            lease_id   = null,
                            updated_at = now()
                        where id = :id and status = 'RUNNING' and lease_id = :leaseId
                        returning status, attempts
                        """)
                .param("id", jobId)
                .param("leaseId", leaseId)
                .param("error", truncate(error))
                .param("delaySeconds", retryDelay.toMillis() / 1000.0)
                .query((rs, n) -> new FailureOutcome(JobStatus.valueOf(rs.getString("status")), rs.getInt("attempts")))
                .optional();
    }

    /**
     * Re-queues RUNNING jobs whose lease expired (their worker crashed or hung) and revokes the lease, so the stale
     * attempt can no longer commit. The lost attempt counts, so a job that keeps killing its worker still ends DEAD.
     * The worker's identity goes to the server log (see {@link StaleJob}), not into the tenant-visible
     * {@code last_error}.
     *
     * @param leases job types with a lease of their own
     */
    List<StaleJob> recoverStale(Duration staleAfter, Map<String, Duration> leases) {
        Map<String, Long> seconds = new HashMap<>();
        leases.forEach((type, lease) -> seconds.put(type, lease.toSeconds()));
        return jdbc.sql("""
                        with stale as (select s.id, s.locked_by
                                       from work_item s
                                       where s.status = 'RUNNING'
                                         and s.locked_at < now() - make_interval(secs => coalesce(
                                             (cast(:leases as jsonb) ->> s.type)::double precision, :staleSeconds))
                                       for update skip locked)
                        update work_item j
                        set attempts   = j.attempts + 1,
                            status     = case when j.attempts + 1 >= j.max_attempts then 'DEAD' else 'READY' end,
                            run_at     = now(),
                            last_error = 'Lease expired: the worker did not finish the job in time',
                            locked_by  = null,
                            locked_at  = null,
                            lease_id   = null,
                            updated_at = now()
                        from stale
                        where j.id = stale.id
                        returning j.id, j.type, stale.locked_by
                        """)
                .param("staleSeconds", (double) staleAfter.toSeconds())
                .param("leases", json.writeValueAsString(seconds))
                .query((rs, n) -> new StaleJob(rs.getObject("id", UUID.class), rs.getString("type"),
                        rs.getString("locked_by")))
                .list();
    }

    /** Deletes DONE jobs last updated before the retention window. DEAD jobs are kept for inspection. */
    int purgeDone(Duration retention) {
        return jdbc.sql("delete from work_item where status = 'DONE' and updated_at < now() - make_interval(secs => :seconds)")
                .param("seconds", (double) retention.toSeconds())
                .update();
    }

    // --- tenant-facing reads and commands (admin API) ---------------------------------------------------------------

    PageResponse<JobDto> page(UUID tenantId, JobStatus status, String type, int page, int size) {
        StringBuilder where = new StringBuilder("tenant_id = :tenantId");
        Map<String, Object> params = new HashMap<>();
        params.put("tenantId", tenantId);
        if (status != null) {
            where.append(" and status = :status");
            params.put("status", status.name());
        }
        if (type != null && !type.isBlank()) {
            where.append(" and type = :type");
            params.put("type", type.strip());
        }
        long total = jdbc.sql("select count(*) from work_item where " + where).params(params).query(Long.class).single();
        if (total == 0) {
            return PageResponse.of(List.of(), page, size, 0);
        }
        List<JobDto> items = jdbc.sql("""
                        select id, type, status, attempts, max_attempts, run_at, locked_at, last_error, created_at,
                               updated_at, payload::text as payload
                        from work_item
                        where %s
                        order by created_at desc, id desc
                        limit :limit offset :offset
                        """.formatted(where))
                .params(params)
                .param("limit", size)
                .param("offset", PageResponse.offset(page, size))
                .query(this::toDto)
                .list();
        return PageResponse.of(items, page, size, total);
    }

    Optional<JobDto> find(UUID tenantId, UUID jobId) {
        return jdbc.sql("""
                        select id, type, status, attempts, max_attempts, run_at, locked_at, last_error, created_at,
                               updated_at, payload::text as payload
                        from work_item where id = :id and tenant_id = :tenantId
                        """)
                .param("id", jobId)
                .param("tenantId", tenantId)
                .query(this::toDto)
                .optional();
    }

    Map<JobStatus, Long> countByStatus(UUID tenantId) {
        Map<JobStatus, Long> counts = new EnumMap<>(JobStatus.class);
        for (JobStatus status : JobStatus.values()) {
            counts.put(status, 0L);
        }
        jdbc.sql("select status, count(*) as n from work_item where tenant_id = :tenantId group by status")
                .param("tenantId", tenantId)
                .query((rs, n) -> counts.put(JobStatus.valueOf(rs.getString("status")), rs.getLong("n")))
                .list();
        return counts;
    }

    /** Gives a DEAD job a fresh set of attempts, due now. False when the job is not DEAD (or not the tenant's). */
    boolean retryDead(UUID tenantId, UUID jobId) {
        return jdbc.sql("""
                        update work_item set status = 'READY', attempts = 0, run_at = now(), updated_at = now()
                        where id = :id and tenant_id = :tenantId and status = 'DEAD'
                        """)
                .param("id", jobId)
                .param("tenantId", tenantId)
                .update() == 1;
    }

    private JobDto toDto(ResultSet rs, int rowNum) throws SQLException {
        return new JobDto(
                rs.getObject("id", UUID.class),
                rs.getString("type"),
                JobStatus.valueOf(rs.getString("status")),
                rs.getInt("attempts"),
                rs.getInt("max_attempts"),
                instant(rs, "run_at"),
                instant(rs, "locked_at"),
                rs.getString("last_error"),
                instant(rs, "created_at"),
                instant(rs, "updated_at"),
                payloadAsMap(rs.getString("payload")));
    }

    /** Payloads are JSON objects in practice; anything else is wrapped as {@code {"value": ...}}. */
    private Map<String, Object> payloadAsMap(String payload) {
        JsonNode node = json.readTree(payload);
        if (node.isObject()) {
            return json.convertValue(node, MAP_OF_OBJECTS);
        }
        Map<String, Object> wrapped = new LinkedHashMap<>();
        wrapped.put("value", json.convertValue(node, Object.class));
        return wrapped;
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private static String truncate(String error) {
        if (error == null) {
            return null;
        }
        return error.length() <= MAX_ERROR_LENGTH ? error : error.substring(0, MAX_ERROR_LENGTH - 3) + "...";
    }
}
