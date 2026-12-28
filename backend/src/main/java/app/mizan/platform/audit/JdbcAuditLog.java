package app.mizan.platform.audit;

import app.mizan.platform.ids.Ids;
import app.mizan.platform.tenancy.TenantContext;
import app.mizan.platform.time.AppClock;
import app.mizan.platform.web.PageResponse;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.Assert;
import org.springframework.util.StringUtils;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@link AuditLog} on {@code audit_event}, plus the paged reads behind {@code GET /api/audit-events}. Entries are
 * written in the caller's transaction and stamped with real time ({@link AppClock#instant()}), never with the tenant's
 * business date: the trail stays ordered by when things really happened. The database enforces append-only: the
 * application role has no UPDATE or DELETE privilege on {@code audit_event}.
 */
@Service
class JdbcAuditLog implements AuditLog {

    private static final TypeReference<Map<String, Object>> MAP_OF_OBJECTS = new TypeReference<>() {
    };

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final ActorProvider actorProvider;
    private final AppClock clock;

    JdbcAuditLog(JdbcClient jdbc, JsonMapper json, ActorProvider actorProvider, AppClock clock) {
        this.jdbc = jdbc;
        this.json = json;
        this.actorProvider = actorProvider;
        this.clock = clock;
    }

    @Override
    @Transactional
    public void record(String action, String entityType, String entityId, String summary, Map<String, ?> data) {
        insert(null, actorProvider.currentActor(), action, entityType, entityId, summary, data);
    }

    @Override
    @Transactional
    public void record(Actor actor, String action, String entityType, String entityId, String summary,
            Map<String, ?> data) {
        insert(null, actor, action, entityType, entityId, summary, data);
    }

    @Override
    @Transactional
    public void recordForEntity(UUID legalEntityId, String action, String entityType, String entityId, String summary,
            Map<String, ?> data) {
        insert(legalEntityId, actorProvider.currentActor(), action, entityType, entityId, summary, data);
    }

    @Override
    @Transactional
    public void recordForEntity(UUID legalEntityId, Actor actor, String action, String entityType, String entityId,
            String summary, Map<String, ?> data) {
        insert(legalEntityId, actor, action, entityType, entityId, summary, data);
    }

    private void insert(UUID legalEntityId, Actor actor, String action, String subjectType, String subjectId,
            String summary, Map<String, ?> data) {
        Assert.notNull(actor, "actor is required");
        Assert.hasText(action, "action is required");
        Assert.hasText(subjectType, "entityType is required");
        Assert.hasText(subjectId, "entityId is required");
        Assert.hasText(summary, "summary is required");
        UUID tenantId = TenantContext.require();
        jdbc.sql("""
                        insert into audit_event (id, tenant_id, entity_id, at, actor_user_id, actor_kind, actor_role,
                                                 action, subject_type, subject_id, summary, data, correlation_id)
                        values (:id, :tenantId, :entityId, :at, :actorUserId, :actorKind, :actorRole,
                                :action, :subjectType, :subjectId, :summary, cast(:data as jsonb), :correlationId)
                        """)
                .param("id", Ids.newId())
                .param("tenantId", tenantId)
                .param("entityId", legalEntityId, Types.OTHER)
                .param("at", OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC))
                .param("actorUserId", actor.userId(), Types.OTHER)
                .param("actorKind", actor.kind())
                .param("actorRole", actor.role(), Types.VARCHAR)
                .param("action", action)
                .param("subjectType", subjectType)
                .param("subjectId", subjectId)
                .param("summary", summary)
                .param("data", json.writeValueAsString(data == null ? Map.of() : data))
                .param("correlationId", Correlation.current().orElse(null), Types.OTHER)
                .update();
    }

    /** One page of the current tenant's audit trail, newest first. {@code page} is zero-based. */
    @Transactional(readOnly = true)
    public PageResponse<AuditEventDto> find(AuditFilter filter, int page, int size) {
        Assert.isTrue(page >= 0, "page must be >= 0");
        Assert.isTrue(size >= 1, "size must be >= 1");
        AuditFilter criteria = filter == null ? AuditFilter.all() : filter;
        // RLS already limits rows to the bound tenant and entity scope; the explicit predicate uses the indexes.
        StringBuilder where = new StringBuilder("e.tenant_id = :tenantId");
        Map<String, Object> params = new HashMap<>();
        params.put("tenantId", TenantContext.require());
        addFilter(where, params, "e.subject_type", "entityType", criteria.entityType());
        addFilter(where, params, "e.subject_id", "entityId", criteria.entityId());
        addFilter(where, params, "e.action", "action", criteria.action());
        addFilter(where, params, "e.actor_kind", "actorKind", criteria.actorKind());

        long total = jdbc.sql("select count(*) from audit_event e where " + where)
                .params(params)
                .query(Long.class)
                .single();
        if (total == 0) {
            return PageResponse.of(List.of(), page, size, 0);
        }
        List<AuditEventDto> items = jdbc.sql("""
                        select e.id, e.at, e.actor_user_id, u.display_name as actor_name, e.actor_kind, e.actor_role,
                               e.action, e.subject_type, e.subject_id, e.entity_id, e.summary, e.data::text as data,
                               e.correlation_id
                        from audit_event e
                        left join app_user u on u.id = e.actor_user_id
                        where %s
                        order by e.at desc, e.id desc
                        limit :limit offset :offset
                        """.formatted(where))
                .params(params)
                .param("limit", size)
                .param("offset", PageResponse.offset(page, size))
                .query(this::toDto)
                .list();
        return PageResponse.of(items, page, size, total);
    }

    /**
     * One page of the current tenant's audit trail, newest first, by keyset ({@code cursor}, issued by this method) or,
     * without a cursor, by zero-based offset {@code page}. The order is {@code (at, id)} descending, so events written
     * while a client pages never shift the pages it has not read yet.
     *
     * @throws app.mizan.platform.web.DomainException 400 {@code invalid_cursor} for a cursor this method did not issue
     */
    @Transactional(readOnly = true)
    public AuditEventPage findPage(AuditFilter filter, String cursor, int page, int size) {
        Assert.isTrue(page >= 0, "page must be >= 0");
        Assert.isTrue(size >= 1, "size must be >= 1");
        AuditFilter criteria = filter == null ? AuditFilter.all() : filter;
        AuditCursor after = StringUtils.hasText(cursor) ? AuditCursor.decode(cursor) : null;
        StringBuilder where = new StringBuilder("e.tenant_id = :tenantId");
        Map<String, Object> params = new HashMap<>();
        params.put("tenantId", TenantContext.require());
        addFilter(where, params, "e.subject_type", "entityType", criteria.entityType());
        addFilter(where, params, "e.subject_id", "entityId", criteria.entityId());
        addFilter(where, params, "e.action", "action", criteria.action());
        addFilter(where, params, "e.actor_kind", "actorKind", criteria.actorKind());

        long total = jdbc.sql("select count(*) from audit_event e where " + where)
                .params(params)
                .query(Long.class)
                .single();
        int reportedPage = after == null ? page : 0;
        if (total == 0) {
            return new AuditEventPage(List.of(), reportedPage, size, 0, null);
        }
        String keyset = "";
        if (after != null) {
            keyset = " and (e.at, e.id) < (:afterAt, :afterId)";
            params.put("afterAt", after.at().atOffset(ZoneOffset.UTC));
            params.put("afterId", after.id());
        }
        List<AuditEventDto> rows = jdbc.sql("""
                        select e.id, e.at, e.actor_user_id, u.display_name as actor_name, e.actor_kind, e.actor_role,
                               e.action, e.subject_type, e.subject_id, e.entity_id, e.summary, e.data::text as data,
                               e.correlation_id
                        from audit_event e
                        left join app_user u on u.id = e.actor_user_id
                        where %s%s
                        order by e.at desc, e.id desc
                        limit :limit offset :offset
                        """.formatted(where, keyset))
                .params(params)
                .param("limit", size + 1)
                .param("offset", after == null ? PageResponse.offset(page, size) : 0L)
                .query(this::toDto)
                .list();
        boolean more = rows.size() > size;
        List<AuditEventDto> items = more ? rows.subList(0, size) : rows;
        String next = more ? AuditCursor.of(items.getLast()).encode() : null;
        return new AuditEventPage(items, reportedPage, size, total, next);
    }

    private static void addFilter(StringBuilder where, Map<String, Object> params, String column, String name,
            String value) {
        if (StringUtils.hasText(value)) {
            where.append(" and ").append(column).append(" = :").append(name);
            params.put(name, value.strip());
        }
    }

    private AuditEventDto toDto(ResultSet rs, int rowNum) throws SQLException {
        return new AuditEventDto(
                rs.getObject("id", UUID.class),
                rs.getObject("at", OffsetDateTime.class).toInstant(),
                rs.getObject("actor_user_id", UUID.class),
                rs.getString("actor_name"),
                rs.getString("actor_kind"),
                rs.getString("actor_role"),
                rs.getString("action"),
                rs.getString("subject_type"),
                rs.getString("subject_id"),
                rs.getObject("entity_id", UUID.class),
                rs.getString("summary"),
                json.readValue(rs.getString("data"), MAP_OF_OBJECTS),
                rs.getObject("correlation_id", UUID.class));
    }
}
