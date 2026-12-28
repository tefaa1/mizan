package app.mizan.platform.approvals;

import app.mizan.platform.audit.Actor;
import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.events.EventHub;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.money.FunctionalAmounts;
import app.mizan.platform.money.Money;
import app.mizan.platform.security.Permission;
import app.mizan.platform.security.StepUp;
import app.mizan.platform.tenancy.EntityScope;
import app.mizan.platform.tenancy.PrincipalKind;
import app.mizan.platform.security.UserGrants;
import app.mizan.platform.security.UserGrants.ValidGrant;
import app.mizan.platform.tenancy.TenantContext;
import app.mizan.platform.time.AppClock;
import app.mizan.platform.web.DomainException;
import app.mizan.platform.web.PageResponse;
import app.mizan.platform.web.Problems;
import java.net.URI;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The approval engine (SPEC 3.1, PRODUCT 6): resolves the entity's policy effective on the business date, opens
 * requests with the levels their amount needs (or auto-approves them at or below the ceiling), and records decisions
 * level by level under segregation of duties. A decision needs the level's permission through a role grant valid on the
 * business date (entity and amount cap included); the maker never decides (also MZ004 in the database) and one person
 * never decides two levels of a request (also UNIQUE (request_id, decided_by)). The last approval calls the subject's
 * {@link ApprovalSubjectHandler#onApproved} in the same transaction, a rejection {@link ApprovalSubjectHandler#onRejected}.
 * Every transition is audited with the threshold that applied and published on the SSE topic {@value #TOPIC}.
 */
@Service
class ApprovalService implements Approvals {

    /** SSE topic of approval changes (permission {@code approvals:read}). */
    static final String TOPIC = "approvals";

    static final URI SEGREGATION_OF_DUTIES = URI.create("/problems/segregation-of-duties");

    /** Inbox lists with {@code mine=true} are filtered in memory over at most this many pending requests. */
    private static final int MINE_SCAN_LIMIT = 1000;

    private static final String SYSTEM_PERSONA = "system";

    private static final String SELECT = """
            select r.id, r.entity_id, r.subject_type, r.subject_id, r.maker_id, r.amount_minor, r.currency, r.policy_id,
                   r.policy_version, r.required_levels, r.current_level, r.state, r.summary, r.payload::text as payload,
                   r.created_at, r.decided_at, r.version, mk.display_name as maker_name, r.party_id, r.category,
                   r.line_manager_user_id, r.escalated_on, r.reminders_sent
            from approval_request r
            left join app_user mk on mk.id = r.maker_id
            """;

    /** A policy effective on a date. */
    record Policy(UUID id, int version, ApprovalRules rules) {
    }

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final AppClock clock;
    private final AuditLog audit;
    private final EventHub events;
    private final UserGrants grants;
    private final ObjectProvider<ApprovalSubjectHandler> handlerProvider;
    private final FunctionalAmounts functional;
    private volatile Map<String, ApprovalSubjectHandler> handlers;

    ApprovalService(JdbcClient jdbc, JsonMapper json, AppClock clock, AuditLog audit, EventHub events,
            UserGrants grants, ObjectProvider<ApprovalSubjectHandler> handlerProvider, FunctionalAmounts functional) {
        this.functional = functional;
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
        this.audit = audit;
        this.events = events;
        this.grants = grants;
        this.handlerProvider = handlerProvider;
    }

    // --- Approvals ----------------------------------------------------------------------------------------------------

    @Override
    @Transactional
    public ApprovalRef open(OpenApproval request) {
        return open(request, true);
    }

    @Override
    @Transactional
    public ApprovalRef openForReview(OpenApproval request) {
        return open(request, false);
    }

    @Override
    @Transactional
    public void cancel(UUID requestId, String reason) {
        Row row = lockRow(requestId);
        if (row.view().state() != ApprovalState.PENDING) {
            throw notPending(row.view());
        }
        UUID tenantId = TenantContext.require();
        jdbc.sql("""
                        update approval_request
                        set state = 'CANCELLED', decided_at = :now, version = version + 1
                        where tenant_id = :tenantId and id = :id
                        """)
                .param("now", Timestamp.from(clock.instant()))
                .param("tenantId", tenantId)
                .param("id", requestId)
                .update();
        ApprovalRequestView cancelled = find(requestId).orElseThrow();
        audit.recordForEntity(cancelled.entityId(), "approval.cancelled", "approval_request", requestId.toString(),
                "Cancelled the approval request: " + cancelled.summary(),
                data(cancelled, Map.of("reason", reason == null ? "" : reason)));
        publish("approval.cancelled", cancelled);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<ApprovalRequestView> findPending(String subjectType, UUID subjectId) {
        return jdbc.sql(SELECT + """
                        where r.tenant_id = :tenantId and r.subject_type = :subjectType and r.subject_id = :subjectId
                          and r.state = 'PENDING'
                        """)
                .param("tenantId", TenantContext.require())
                .param("subjectType", subjectType)
                .param("subjectId", subjectId)
                .query(this::row)
                .optional()
                .map(Row::view);
    }

    /** r2a 6.4 Q2: PENDING requests whose next level is the LINE_MANAGER level of {@code managerUserId}. */
    @Override
    @Transactional(readOnly = true)
    public List<ApprovalRequestView> awaitingLineManager(UUID managerUserId) {
        List<Row> rows = jdbc.sql(SELECT + """
                        where r.tenant_id = :tenantId and r.state = 'PENDING' and r.line_manager_user_id = :manager
                        order by r.created_at
                        """)
                .param("tenantId", TenantContext.require())
                .param("manager", managerUserId)
                .query(this::row)
                .list();
        return toDtos(rows, managerUserId).stream()
                .filter(ApprovalRequestDto::decidableByMe)
                .map(dto -> rows.stream().filter(r -> r.view().id().equals(dto.id())).findFirst().orElseThrow().view())
                .toList();
    }

    // --- engine -------------------------------------------------------------------------------------------------------

    private ApprovalRef open(OpenApproval request, boolean autoApprovalAllowed) {
        UUID tenantId = TenantContext.require();
        findPending(request.subjectType(), request.subjectId()).ifPresent(pending -> {
            throw new DomainException("approval_pending", "This item already waits for an approval.",
                    HttpStatus.CONFLICT, Map.of("requestId", pending.id()));
        });
        LocalDate today = clock.today();
        Policy policy = activePolicy(request.entityId(), request.subjectType(), today)
                .orElseThrow(() -> new DomainException("no_active_policy", "The approval matrix of this entity has no "
                        + "active rule for " + request.subjectType() + " on " + today + ".", HttpStatus.CONFLICT,
                        Map.of("subjectType", request.subjectType())));
        Long amountMinor = request.amount() == null ? null : request.amount().minor();
        Long limitMinor = limitAmount(request.entityId(), request.amount(), today);
        ApprovalRules rules = policy.rules().forCategory(request.category());
        List<ApprovalRules.Level> levels = rules.requiredLevels(limitMinor);
        boolean auto = autoApprovalAllowed && rules.autoApproves(limitMinor);
        UUID lineManager = levels.stream().anyMatch(ApprovalRules.Level::lineManager) && request.partyId() != null
                ? jdbc.sql("select manager_user_id from party where tenant_id = :tenantId and id = :id")
                        .param("tenantId", tenantId)
                        .param("id", request.partyId())
                        .query(UUID.class)
                        .optional()
                        .orElse(null)
                : null;
        UUID id = Ids.newId();
        Instant now = clock.instant();
        jdbc.sql("""
                        insert into approval_request (id, tenant_id, entity_id, subject_type, subject_id, maker_id,
                                                      amount_minor, currency, policy_id, policy_version,
                                                      required_levels, current_level, state, summary, payload,
                                                      decided_at, party_id, category, line_manager_user_id)
                        values (:id, :tenantId, :entityId, :subjectType, :subjectId, :makerId, :amountMinor, :currency,
                                :policyId, :policyVersion, :requiredLevels, 0, :state, :summary,
                                cast(:payload as jsonb), :decidedAt, :partyId, :category, :lineManager)
                        """)
                .param("partyId", request.partyId())
                .param("category", request.category())
                .param("lineManager", lineManager)
                .param("id", id)
                .param("tenantId", tenantId)
                .param("entityId", request.entityId())
                .param("subjectType", request.subjectType())
                .param("subjectId", request.subjectId())
                .param("makerId", request.makerId())
                .param("amountMinor", amountMinor)
                .param("currency", request.amount() == null ? null : request.amount().currency())
                .param("policyId", policy.id())
                .param("policyVersion", policy.version())
                .param("requiredLevels", auto ? 0 : levels.size())
                .param("state", auto ? ApprovalState.APPROVED.name() : ApprovalState.PENDING.name())
                .param("summary", request.summary())
                .param("payload", request.payload() == null ? "{}" : json.writeValueAsString(request.payload()))
                .param("decidedAt", auto ? Timestamp.from(now) : null)
                .update();
        ApprovalRequestView view = find(id).orElseThrow();
        if (auto) {
            Map<String, Object> threshold = new LinkedHashMap<>();
            threshold.put("autoApproveCeilingMinor", rules.autoApproveCeilingMinor());
            threshold.put("amountMinor", amountMinor);
            threshold.put("policyId", policy.id().toString());
            threshold.put("policyVersion", policy.version());
            audit.recordForEntity(view.entityId(), Actor.rule(), "approval.auto_approved", "approval_request",
                    id.toString(), "Auto-approved at or below the ceiling: " + view.summary(),
                    data(view, Map.of("threshold", threshold)));
            handler(view.subjectType()).onApproved(view, systemUserId().orElse(null));
            publish("approval.approved", view);
        } else {
            audit.recordForEntity(view.entityId(), "approval.requested", "approval_request", id.toString(),
                    "Requested approval (" + levels.size() + (levels.size() == 1 ? " level" : " levels") + "): "
                            + view.summary(),
                    data(view, Map.of("levels", levels.stream().map(this::levelData).toList())));
            publish("approval.requested", view);
        }
        return new ApprovalRef(id, view.state(), view.requiredLevels());
    }

    /**
     * Records {@code deciderId}'s decision on the next level of the request.
     *
     * @param expectedVersion the request version the decider saw (If-Match)
     * @throws DomainException 404 {@code not_found}, 412 {@code stale_version}, 409 {@code approval_not_pending},
     *                         409 {@code segregation_of_duties} (rules {@code maker_cannot_decide},
     *                         {@code one_decision_per_person}), 403 {@code missing_permission}, 400
     *                         {@code reason_required} for a rejection without a reason
     */
    @Transactional
    ApprovalRequestView decide(UUID requestId, UUID deciderId, ApprovalDecision decision, String reason,
            int expectedVersion) {
        return decide(requestId, deciderId, decision, reason, null, expectedVersion);
    }

    /**
     * Records {@code deciderId}'s decision on the next level of the request (r2a 6.3, 7.6 extensions: RETURN, VERIFY
     * evidence, LINE_MANAGER levels, portal deciders, step-up).
     */
    @Transactional
    ApprovalRequestView decide(UUID requestId, UUID deciderId, ApprovalDecision decision, String reason,
            JsonNode evidence, int expectedVersion) {
        UUID tenantId = TenantContext.require();
        Row row = lockRow(requestId);
        ApprovalRequestView request = row.view();
        if (request.version() != expectedVersion) {
            throw Problems.staleVersion(request.version());
        }
        if (request.state() != ApprovalState.PENDING) {
            throw notPending(request);
        }
        if (request.makerId().equals(deciderId)) {
            throw segregation("maker_cannot_decide", "You made this item, so someone else has to decide it.",
                    request.id());
        }
        boolean decidedBefore = jdbc.sql("""
                        select count(*) from approval_decision
                        where tenant_id = :tenantId and request_id = :requestId and decided_by = :deciderId
                        """)
                .param("tenantId", tenantId)
                .param("requestId", requestId)
                .param("deciderId", deciderId)
                .query(Long.class)
                .single() > 0;
        if (decidedBefore) {
            throw segregation("one_decision_per_person",
                    "You already decided a level of this request; another person decides the next one.", request.id());
        }
        String trimmedReason = reason == null || reason.isBlank() ? null : reason.strip();
        if (decision != ApprovalDecision.APPROVE && trimmedReason == null) {
            throw DomainException.badRequest("reason_required", decision == ApprovalDecision.RETURN
                    ? "Say what information is missing." : "Say why you reject it.");
        }
        int level = request.currentLevel() + 1;
        ApprovalSubjectHandler handler = handler(request.subjectType());
        Policy policy = policy(request.policyId())
                .orElseThrow(() -> new IllegalStateException("Approval request " + requestId + " has no policy"));
        ApprovalRules rules = policy.rules().forCategory(request.category());
        ApprovalRules.Level rule = rules.level(level)
                .orElseThrow(() -> new IllegalStateException("Policy " + policy.id() + " has no level " + level));
        LocalDate today = clock.today();
        Long amountMinor = request.amount() == null ? null : request.amount().minor();
        boolean portal = EntityScope.principalKind().map(kind -> kind == PrincipalKind.PORTAL).orElse(false);
        boolean byLineManager = rule.lineManager() && row.lineManagerUserId() != null
                && !row.lineManagerUserId().equals(request.makerId());
        String permissionWire;
        if (byLineManager) {
            if (!row.lineManagerUserId().equals(deciderId)) {
                throw new DomainException("not_line_manager", "Only the line manager decides this level.",
                        HttpStatus.FORBIDDEN, Map.of("level", level));
            }
            permissionWire = "LINE_MANAGER";
        } else {
            if (portal) {
                throw new DomainException("not_line_manager", "Only the line manager decides this level.",
                        HttpStatus.FORBIDDEN, Map.of("level", level));
            }
            Permission permission = rule.lineManager() && rule.fallbackPermission() != null
                    ? Permission.fromWire(rule.fallbackPermission()).orElseThrow(() -> new IllegalStateException(
                            "Unknown fallback permission " + rule.fallbackPermission()))
                    : permission(rule, handler);
            if (!UserGrants.covers(grants.validGrants(deciderId, today), permission, request.entityId(),
                    limitAmount(request.entityId(), request.amount(), today))) {
                throw new DomainException("missing_permission", "Deciding level " + level + " of this request needs "
                        + "the " + permission.wire() + " permission for this entity and amount.",
                        HttpStatus.FORBIDDEN, Map.of("permission", permission.wire(), "level", level));
            }
            permissionWire = permission.wire();
        }
        if (rule.verify() && decision == ApprovalDecision.APPROVE) {
            for (String member : rule.evidence()) {
                JsonNode value = evidence == null ? null : evidence.get(member);
                if (value == null || value.isNull() || value.asString().isBlank()) {
                    throw new DomainException("evidence_required", "This level needs the call-back evidence: "
                            + String.join(", ", rule.evidence()) + ".", HttpStatus.UNPROCESSABLE_CONTENT,
                            Map.of("evidence", rule.evidence()));
                }
            }
        }
        handler.beforeDecision(request, deciderId, decision);
        if (decision == ApprovalDecision.APPROVE && (rule.stepUp() || rules.stepUp())) {
            StepUp.require();
        }

        Map<String, Object> threshold = new LinkedHashMap<>();
        threshold.put("level", level);
        threshold.put("requiredLevels", request.requiredLevels());
        threshold.put("permission", permissionWire);
        threshold.put("kind", rule.kind());
        threshold.put("maxAmountMinor", rule.maxAmountMinor());
        threshold.put("amountMinor", amountMinor);
        threshold.put("currency", request.amount() == null ? null : request.amount().currency());
        threshold.put("policyId", policy.id().toString());
        threshold.put("policyVersion", policy.version());
        threshold.put("businessDate", today.toString());
        Instant now = clock.instant();
        jdbc.sql("""
                        insert into approval_decision (id, tenant_id, entity_id, request_id, level, decided_by, decision,
                                                       reason, threshold, decided_at, evidence)
                        values (:id, :tenantId, :entityId, :requestId, :level, :decidedBy, :decision, :reason,
                                cast(:threshold as jsonb), :decidedAt, cast(:evidence as jsonb))
                        """)
                .param("id", Ids.newId())
                .param("tenantId", tenantId)
                .param("entityId", request.entityId())
                .param("requestId", requestId)
                .param("level", level)
                .param("decidedBy", deciderId)
                .param("decision", decision.name())
                .param("reason", trimmedReason)
                .param("threshold", json.writeValueAsString(threshold))
                .param("decidedAt", Timestamp.from(now))
                .param("evidence", evidence == null || !evidence.isObject() ? null : json.writeValueAsString(evidence))
                .update();

        boolean last = level >= request.requiredLevels();
        String nextState = switch (decision) {
            case REJECT -> ApprovalState.REJECTED.name();
            case RETURN -> ApprovalState.RETURNED.name();
            case APPROVE -> last ? ApprovalState.APPROVED.name() : ApprovalState.PENDING.name();
        };
        jdbc.sql("""
                        update approval_request
                        set current_level = :level, state = :state, version = version + 1,
                            decided_at = case when :state = 'PENDING' then null else cast(:now as timestamptz) end
                        where tenant_id = :tenantId and id = :id
                        """)
                .param("level", decision == ApprovalDecision.APPROVE ? level : request.currentLevel())
                .param("state", nextState)
                .param("now", Timestamp.from(now))
                .param("tenantId", tenantId)
                .param("id", requestId)
                .update();
        ApprovalRequestView decided = find(requestId).orElseThrow();
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("threshold", threshold);
        details.put("decision", decision.name());
        if (trimmedReason != null) {
            details.put("reason", trimmedReason);
        }
        if (decision == ApprovalDecision.REJECT) {
            audit.recordForEntity(decided.entityId(), "approval.rejected", "approval_request", requestId.toString(),
                    "Rejected at level " + level + ": " + decided.summary(), data(decided, details));
            handler.onRejected(decided, deciderId, trimmedReason);
            publish("approval.rejected", decided);
        } else if (decision == ApprovalDecision.RETURN) {
            audit.recordForEntity(decided.entityId(), "approval.returned", "approval_request", requestId.toString(),
                    "Returned for information at level " + level + ": " + decided.summary(), data(decided, details));
            handler.onReturned(decided, deciderId, trimmedReason);
            publish("approval.returned", decided);
        } else if (last) {
            audit.recordForEntity(decided.entityId(), "approval.approved", "approval_request", requestId.toString(),
                    "Approved (level " + level + " of " + request.requiredLevels() + "): " + decided.summary(),
                    data(decided, details));
            handler.onApproved(decided, deciderId);
            publish("approval.approved", decided);
        } else {
            audit.recordForEntity(decided.entityId(), "approval.level_approved", "approval_request",
                    requestId.toString(), "Approved level " + level + " of " + request.requiredLevels() + ": "
                            + decided.summary(), data(decided, details));
            handler.onLevelApproved(decided, deciderId, level, evidence);
            publish("approval.level_approved", decided);
        }
        return decided;
    }

    /** One request as the inbox shows it to {@code viewerId}. */
    @Transactional(readOnly = true)
    Optional<ApprovalRequestDto> get(UUID requestId, UUID viewerId) {
        return jdbc.sql(SELECT + "where r.tenant_id = :tenantId and r.id = :id")
                .param("tenantId", TenantContext.require())
                .param("id", requestId)
                .query(this::row)
                .optional()
                .map(row -> toDtos(List.of(row), viewerId).getFirst());
    }

    /** The inbox: requests in the caller's entity scope, newest first; {@code mine} = those {@code viewerId} can decide. */
    @Transactional(readOnly = true)
    PageResponse<ApprovalRequestDto> list(ApprovalState state, boolean mine, String subjectType, UUID viewerId,
            int page, int size) {
        return list(state, mine, subjectType, null, null, null, viewerId, page, size);
    }

    /** r2a 6.3: also filters {@code category}, {@code partyId} and {@code escalated}. */
    @Transactional(readOnly = true)
    PageResponse<ApprovalRequestDto> list(ApprovalState state, boolean mine, String subjectType, String category,
            UUID partyId, Boolean escalated, UUID viewerId, int page, int size) {
        UUID tenantId = TenantContext.require();
        StringBuilder where = new StringBuilder("where r.tenant_id = :tenantId");
        Map<String, Object> params = new HashMap<>();
        params.put("tenantId", tenantId);
        ApprovalState effectiveState = mine ? ApprovalState.PENDING : state;
        if (mine && state != null && state != ApprovalState.PENDING) {
            return PageResponse.of(List.of(), page, size, 0);
        }
        if (effectiveState != null) {
            where.append(" and r.state = :state");
            params.put("state", effectiveState.name());
        }
        if (subjectType != null && !subjectType.isBlank()) {
            where.append(" and r.subject_type = :subjectType");
            params.put("subjectType", subjectType.strip());
        }
        if (category != null && !category.isBlank()) {
            where.append(" and r.category = :category");
            params.put("category", category.strip());
        }
        if (partyId != null) {
            where.append(" and r.party_id = :partyId");
            params.put("partyId", partyId);
        }
        if (escalated != null) {
            where.append(escalated ? " and r.escalated_on is not null" : " and r.escalated_on is null");
        }
        String order = " order by r.created_at desc, r.id desc";
        if (mine) {
            List<Row> rows = jdbc.sql(SELECT + where + order + " limit " + MINE_SCAN_LIMIT)
                    .params(params)
                    .query(this::row)
                    .list();
            List<ApprovalRequestDto> decidable = toDtos(rows, viewerId).stream()
                    .filter(ApprovalRequestDto::decidableByMe)
                    .toList();
            int from = (int) Math.min(PageResponse.offset(page, size), decidable.size());
            int to = Math.min(from + size, decidable.size());
            return PageResponse.of(decidable.subList(from, to), page, size, decidable.size());
        }
        long total = jdbc.sql("select count(*) from approval_request r " + where)
                .params(params)
                .query(Long.class)
                .single();
        List<Row> rows = jdbc.sql(SELECT + where + order + " limit :limit offset :offset")
                .params(params)
                .param("limit", size)
                .param("offset", PageResponse.offset(page, size))
                .query(this::row)
                .list();
        return PageResponse.of(toDtos(rows, viewerId), page, size, total);
    }

    // --- helpers ------------------------------------------------------------------------------------------------------

    /**
     * The amount that levels, ceilings and grant caps are compared with: policies and grants state functional-currency
     * minor units, so a foreign amount is converted; without a rate no limit covers it. Null for requests without one.
     */
    private Long limitAmount(UUID entityId, Money amount, LocalDate on) {
        return amount == null ? null : functional.capAmount(entityId, amount.minor(), amount.currency(), on);
    }

    /** A request row with what the inbox needs beyond the view. */
    record Row(ApprovalRequestView view, String makerName, UUID lineManagerUserId, LocalDate escalatedOn,
            int remindersSent) {
    }

    private List<ApprovalRequestDto> toDtos(List<Row> rows, UUID viewerId) {
        if (rows.isEmpty()) {
            return List.of();
        }
        UUID tenantId = TenantContext.require();
        List<UUID> ids = rows.stream().map(row -> row.view().id()).toList();
        Map<UUID, List<ApprovalRequestDto.DecisionDto>> decisions = jdbc.sql("""
                        select d.request_id, d.level, d.decided_by, u.display_name, d.decision, d.reason, d.decided_at,
                               d.evidence::text as evidence
                        from approval_decision d
                        left join app_user u on u.id = d.decided_by
                        where d.tenant_id = :tenantId and d.request_id in (:ids)
                        order by d.request_id, d.level
                        """)
                .param("tenantId", tenantId)
                .param("ids", ids)
                .query((rs, n) -> Map.entry(rs.getObject("request_id", UUID.class),
                        new ApprovalRequestDto.DecisionDto(rs.getInt("level"), rs.getObject("decided_by", UUID.class),
                                rs.getString("display_name"), ApprovalDecision.valueOf(rs.getString("decision")),
                                rs.getString("reason"), instant(rs, "decided_at"),
                                rs.getString("evidence") == null ? null : json.readTree(rs.getString("evidence")))))
                .list()
                .stream()
                .collect(Collectors.groupingBy(Map.Entry::getKey, LinkedHashMap::new,
                        Collectors.mapping(Map.Entry::getValue, Collectors.toList())));
        List<UUID> policyIds = rows.stream().map(row -> row.view().policyId()).filter(id -> id != null).distinct()
                .toList();
        Map<UUID, Policy> policies = policyIds.isEmpty() ? Map.of() : jdbc.sql("""
                        select id, version, rules::text as rules from approval_policy
                        where tenant_id = :tenantId and id in (:ids)
                        """)
                .param("tenantId", tenantId)
                .param("ids", policyIds)
                .query(this::policyRow)
                .list()
                .stream()
                .collect(Collectors.toMap(Policy::id, Function.identity()));
        boolean anyPending = rows.stream().anyMatch(row -> row.view().state() == ApprovalState.PENDING);
        List<ValidGrant> viewerGrants = viewerId != null && anyPending
                ? grants.validGrants(viewerId, clock.today()) : List.of();

        List<ApprovalRequestDto> result = new ArrayList<>();
        for (Row row : rows) {
            ApprovalRequestView view = row.view();
            List<ApprovalRequestDto.DecisionDto> made = decisions.getOrDefault(view.id(), List.of());
            ApprovalRequestDto.NextLevel next = null;
            boolean decidable = false;
            Policy policy = view.policyId() == null ? null : policies.get(view.policyId());
            if (view.state() == ApprovalState.PENDING && policy != null) {
                ApprovalRules rules = policy.rules().forCategory(view.category());
                Optional<ApprovalRules.Level> rule = rules.level(view.currentLevel() + 1);
                Optional<ApprovalSubjectHandler> handler = Optional.ofNullable(handlers().get(view.subjectType()));
                if (rule.isPresent()) {
                    String wire = rule.get().permission() != null ? rule.get().permission()
                            : handler.map(h -> h.defaultPermission().wire()).orElse(null);
                    ApprovalRules.Level lvl = rule.get();
                    boolean byManager = lvl.lineManager() && row.lineManagerUserId() != null
                            && !row.lineManagerUserId().equals(view.makerId());
                    if (lvl.lineManager() && lvl.fallbackPermission() != null) {
                        wire = byManager ? null : lvl.fallbackPermission();
                    }
                    next = new ApprovalRequestDto.NextLevel(lvl.level(), wire, lvl.maxAmountMinor(), lvl.kind(),
                            lvl.evidence(), lvl.stepUp() || rules.stepUp());
                    Optional<Permission> permission = wire == null ? Optional.empty() : Permission.fromWire(wire);
                    decidable = byManager ? viewerId != null && viewerId.equals(row.lineManagerUserId())
                            && made.stream().noneMatch(d -> viewerId.equals(d.decidedBy()))
                            : viewerId != null
                            && !viewerId.equals(view.makerId())
                            && made.stream().noneMatch(d -> viewerId.equals(d.decidedBy()))
                            && handler.isPresent()
                            && permission.isPresent()
                            // an uncapped grant needs no conversion
                            && (UserGrants.covers(viewerGrants, permission.get(), view.entityId(), Long.MAX_VALUE)
                                    || UserGrants.covers(viewerGrants, permission.get(), view.entityId(),
                                            limitAmount(view.entityId(), view.amount(), clock.today())));
                }
            }
            result.add(new ApprovalRequestDto(view.id(), view.entityId(), view.subjectType(), view.subjectId(),
                    view.makerId(), row.makerName(), view.amount(), view.policyId(), view.policyVersion(),
                    view.requiredLevels(), view.currentLevel(), view.state(), view.summary(), view.payload(),
                    view.createdAt(), view.decidedAt(), view.version(), next, decidable, made, view.partyId(),
                    view.category(), row.escalatedOn(), row.remindersSent()));
        }
        return result;
    }

    private Optional<ApprovalRequestView> find(UUID requestId) {
        return jdbc.sql(SELECT + "where r.tenant_id = :tenantId and r.id = :id")
                .param("tenantId", TenantContext.require())
                .param("id", requestId)
                .query(this::row)
                .optional()
                .map(Row::view);
    }

    /** The request, locked for the decision; 404 when it is not visible (another tenant, outside the entity scope). */
    private Row lockRow(UUID requestId) {
        return jdbc.sql(SELECT + "where r.tenant_id = :tenantId and r.id = :id for update of r")
                .param("tenantId", TenantContext.require())
                .param("id", requestId)
                .query(this::row)
                .optional()
                .orElseThrow(() -> DomainException.notFound("Approval request", requestId));
    }

    /** The policy of the entity and subject type effective on {@code date} (the newest version when several are). */
    Optional<Policy> activePolicy(UUID entityId, String subjectType, LocalDate date) {
        return jdbc.sql("""
                        select id, version, rules::text as rules
                        from approval_policy
                        where tenant_id = :tenantId and entity_id = :entityId and subject_type = :subjectType
                          and state in ('ACTIVE', 'SUPERSEDED')
                          and effective_from <= :date and (effective_to is null or effective_to >= :date)
                        order by version desc
                        limit 1
                        """)
                .param("tenantId", TenantContext.require())
                .param("entityId", entityId)
                .param("subjectType", subjectType)
                .param("date", date)
                .query(this::policyRow)
                .optional();
    }

    private Optional<Policy> policy(UUID policyId) {
        if (policyId == null) {
            return Optional.empty();
        }
        return jdbc.sql("select id, version, rules::text as rules from approval_policy where tenant_id = :tenantId and id = :id")
                .param("tenantId", TenantContext.require())
                .param("id", policyId)
                .query(this::policyRow)
                .optional();
    }

    private Policy policyRow(ResultSet rs, int n) throws SQLException {
        return new Policy(rs.getObject("id", UUID.class), rs.getInt("version"),
                ApprovalRules.parse(json.readTree(rs.getString("rules"))));
    }

    private Row row(ResultSet rs, int n) throws SQLException {
        long amount = rs.getLong("amount_minor");
        Money money = rs.wasNull() ? null : Money.of(amount, rs.getString("currency").strip());
        int policyVersion = rs.getInt("policy_version");
        Integer version = rs.wasNull() ? null : policyVersion;
        JsonNode payload = json.readTree(rs.getString("payload"));
        ApprovalRequestView view = new ApprovalRequestView(rs.getObject("id", UUID.class),
                rs.getObject("entity_id", UUID.class), rs.getString("subject_type"),
                rs.getObject("subject_id", UUID.class), rs.getObject("maker_id", UUID.class), money,
                rs.getObject("policy_id", UUID.class), version, rs.getInt("required_levels"),
                rs.getInt("current_level"), ApprovalState.valueOf(rs.getString("state")), rs.getString("summary"),
                payload, instant(rs, "created_at"), instant(rs, "decided_at"), rs.getInt("version"),
                rs.getObject("party_id", UUID.class), rs.getString("category"));
        return new Row(view, rs.getString("maker_name"), rs.getObject("line_manager_user_id", UUID.class),
                rs.getObject("escalated_on", LocalDate.class), rs.getInt("reminders_sent"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private Permission permission(ApprovalRules.Level rule, ApprovalSubjectHandler handler) {
        if (rule.permission() == null) {
            return handler.defaultPermission();
        }
        return Permission.fromWire(rule.permission()).orElseThrow(() -> new IllegalStateException(
                "Approval policy level " + rule.level() + " names the unknown permission " + rule.permission()));
    }

    private ApprovalSubjectHandler handler(String subjectType) {
        ApprovalSubjectHandler handler = handlers().get(subjectType);
        if (handler == null) {
            throw new IllegalStateException("No ApprovalSubjectHandler bean handles subject type " + subjectType);
        }
        return handler;
    }

    private Map<String, ApprovalSubjectHandler> handlers() {
        Map<String, ApprovalSubjectHandler> byType = handlers;
        if (byType == null) {
            Map<String, ApprovalSubjectHandler> collected = new HashMap<>();
            handlerProvider.orderedStream().forEach(handler -> {
                ApprovalSubjectHandler previous = collected.putIfAbsent(handler.subjectType(), handler);
                if (previous != null && previous != handler) {
                    throw new IllegalStateException("Two ApprovalSubjectHandler beans handle " + handler.subjectType()
                            + ": " + previous.getClass().getName() + " and " + handler.getClass().getName());
                }
            });
            byType = Map.copyOf(collected);
            handlers = byType;
        }
        return byType;
    }

    /** The tenant's own user (persona {@code system}), the approver of record of an auto-approval. */
    private Optional<UUID> systemUserId() {
        return jdbc.sql("select id from app_user where tenant_id = :tenantId and persona_key = :persona")
                .param("tenantId", TenantContext.require())
                .param("persona", SYSTEM_PERSONA)
                .query(UUID.class)
                .optional();
    }

    private Map<String, Object> levelData(ApprovalRules.Level level) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("level", level.level());
        data.put("permission", level.permission());
        data.put("maxAmountMinor", level.maxAmountMinor());
        return data;
    }

    private static Map<String, Object> data(ApprovalRequestView view, Map<String, ?> extra) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("subjectType", view.subjectType());
        data.put("subjectId", view.subjectId().toString());
        data.put("state", view.state().name());
        data.put("requiredLevels", view.requiredLevels());
        data.put("currentLevel", view.currentLevel());
        if (view.amount() != null) {
            data.put("amountMinor", view.amount().minor());
            data.put("currency", view.amount().currency());
        }
        data.putAll(extra);
        return data;
    }

    private void publish(String event, ApprovalRequestView view) {
        ObjectNode payload = json.createObjectNode();
        payload.put("id", view.id().toString());
        payload.put("entityId", view.entityId().toString());
        payload.put("subjectType", view.subjectType());
        payload.put("subjectId", view.subjectId().toString());
        payload.put("state", view.state().name());
        payload.put("currentLevel", view.currentLevel());
        payload.put("requiredLevels", view.requiredLevels());
        payload.put("version", view.version());
        events.publish(TOPIC, event, payload);
    }

    private static DomainException notPending(ApprovalRequestView request) {
        return new DomainException("approval_not_pending", "This request is already " + request.state() + ".",
                HttpStatus.CONFLICT, Map.of("state", request.state().name()));
    }

    private static DomainException segregation(String rule, String message, UUID requestId) {
        return new DomainException(SEGREGATION_OF_DUTIES, "segregation_of_duties", message, HttpStatus.CONFLICT,
                Map.of("rule", rule, "requestId", requestId));
    }
}
