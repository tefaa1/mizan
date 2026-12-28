package app.mizan.postingrules.internal;

import app.mizan.ledger.JournalComposer;
import app.mizan.ledger.JournalComposer.AccountRef;
import app.mizan.ledger.JournalComposer.LineDraft;
import app.mizan.ledger.LedgerReposts;
import app.mizan.platform.approvals.ApprovalDecision;
import app.mizan.platform.approvals.ApprovalRef;
import app.mizan.platform.approvals.ApprovalRequestView;
import app.mizan.platform.approvals.ApprovalSubjectHandler;
import app.mizan.platform.approvals.ApprovalSubjectTypes;
import app.mizan.platform.approvals.Approvals;
import app.mizan.platform.approvals.OpenApproval;
import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.entity.EntityContext;
import app.mizan.platform.entity.LegalEntity;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.jobs.JobHandler;
import app.mizan.platform.jobs.JobQueue;
import app.mizan.platform.security.CurrentUser;
import app.mizan.platform.security.Permission;
import app.mizan.platform.tenancy.TenantContext;
import app.mizan.platform.time.AppClock;
import app.mizan.platform.web.DomainException;
import app.mizan.postingrules.RepostPeriod;
import app.mizan.postingrules.RulesetState;
import app.mizan.postingrules.web.CreateRulesetRequest;
import app.mizan.postingrules.web.PostingRulesetDetail;
import app.mizan.postingrules.web.RulesetTransitionRequest;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The posting-ruleset editor (r2b P1..P3), the RULESET_ACTIVATION approval subject and the {@code postingrules.repost}
 * job.
 */
@Service
public class RulesetEditor implements ApprovalSubjectHandler, JobHandler {

    public static final String REPOST_JOB = "postingrules.repost";
    static final int MAX_SIMULATED_EVENTS = 20_000;
    static final int SAMPLE = 20;
    static final int REPOST_BATCH = 200;

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final EntityContext entities;
    private final CurrentUser user;
    private final Approvals approvals;
    private final AuditLog audit;
    private final AppClock clock;
    private final RulesetComposer composer;
    private final JobQueue jobs;
    private final LedgerReposts reposts;

    RulesetEditor(JdbcClient jdbc, JsonMapper json, EntityContext entities, CurrentUser user, Approvals approvals,
            AuditLog audit, AppClock clock, RulesetComposer composer, JobQueue jobs, LedgerReposts reposts) {
        this.jdbc = jdbc;
        this.json = json;
        this.entities = entities;
        this.user = user;
        this.approvals = approvals;
        this.audit = audit;
        this.clock = clock;
        this.composer = composer;
        this.jobs = jobs;
        this.reposts = reposts;
    }

    // ------------------------------------------------------------------ P1, P2

    @Transactional
    public PostingRulesetDetail create(CreateRulesetRequest request) {
        LegalEntity entity = entities.requireEntity();
        if (request == null || request.basedOnId() == null) {
            throw DomainException.badRequest("invalid_request", "basedOnId is required.");
        }
        Row base = row(request.basedOnId(), entity.id());
        if ("OPENING".equals(base.purpose)) {
            throw DomainException.conflict("opening_ruleset_read_only", "The OPENING ruleset is read-only.");
        }
        int drafts = jdbc.sql("""
                        select count(*) from posting.posting_ruleset
                        where entity_id = :e and purpose = :p and state in ('DRAFT', 'SIMULATED')
                        """).param("e", entity.id()).param("p", base.purpose).query(Integer.class).single();
        if (drafts > 0) {
            throw DomainException.conflict("ruleset_draft_exists",
                    "A draft of this purpose exists already; edit it or let it be decided first.");
        }
        String code = "SYSTEM".equals(base.kind) ? customCode(entity.code()) : base.code;
        ObjectNode definition = (ObjectNode) (request.definition() != null && request.definition().isObject()
                ? request.definition() : base.definition).deepCopy();
        definition.put("code", code);
        parse(entity.id(), definition);
        int versionNo = jdbc.sql("""
                        select coalesce(max(version_no), 0) + 1 from posting.posting_ruleset
                        where entity_id = :e and code = :c
                        """).param("e", entity.id()).param("c", code).query(Integer.class).single();
        UUID id = Ids.newId();
        jdbc.sql("""
                        insert into posting.posting_ruleset (id, tenant_id, entity_id, code, version_no, name_en, name_ar,
                                                             country_pack, kind, purpose, state, definition,
                                                             definition_sha256, based_on_id, created_by, created_at)
                        values (:id, :tenant, :e, :code, :versionNo, :nameEn, :nameAr, :pack, 'CUSTOM', :purpose, 'DRAFT',
                                cast(:definition as jsonb), :sha, :basedOn, :by, :now)
                        """)
                .param("id", id).param("tenant", TenantContext.require()).param("e", entity.id())
                .param("code", code).param("versionNo", versionNo)
                .param("nameEn", definition.path("nameEn").asString(code))
                .param("nameAr", definition.path("nameAr").asString(code))
                .param("pack", base.countryPack).param("purpose", base.purpose)
                .param("definition", CanonicalJson.text(json, definition))
                .param("sha", CanonicalJson.sha256(json, definition)).param("basedOn", base.id)
                .param("by", user.userId()).param("now", now()).update();
        audit.recordForEntity(entity.id(), "ruleset.draft_created", "posting_ruleset", id.toString(),
                "Created the draft ruleset " + code + " v" + versionNo,
                Map.of("code", code, "versionNo", versionNo, "basedOnId", base.id.toString()));
        return detail(id, null);
    }

    static String customCode(String entityCode) {
        String c = (entityCode == null ? "ENTITY" : entityCode).toUpperCase().replaceAll("[^A-Z0-9-]", "-");
        if (c.isEmpty() || !Character.isLetter(c.charAt(0))) {
            c = "E" + c;
        }
        if (c.length() > 33) {
            c = c.substring(0, 33);
        }
        return c + "-CUSTOM";
    }

    @Transactional
    public PostingRulesetDetail update(UUID id, Integer expectedVersion, JsonNode newDefinition) {
        LegalEntity entity = entities.requireEntity();
        Row r = lockRow(id, entity.id(), expectedVersion);
        if (!"CUSTOM".equals(r.kind) || !(r.state.equals("DRAFT") || r.state.equals("SIMULATED"))) {
            throw DomainException.conflict("ruleset_not_editable", "Only a DRAFT or SIMULATED custom ruleset is edited.");
        }
        if (newDefinition == null || !newDefinition.isObject()) {
            throw invalid(List.of(new RulesetParser.ParseError(null, "", "definition must be an object")));
        }
        ObjectNode definition = (ObjectNode) newDefinition.deepCopy();
        definition.put("code", r.code);
        parse(entity.id(), definition);
        jdbc.sql("""
                        update posting.posting_ruleset
                        set definition = cast(:definition as jsonb), definition_sha256 = :sha, state = 'DRAFT',
                            name_en = :nameEn, name_ar = :nameAr, simulation = null, simulated_definition_sha256 = null,
                            simulated_period_id = null, simulated_at = null, simulated_by = null, version = version + 1
                        where id = :id
                        """)
                .param("definition", CanonicalJson.text(json, definition))
                .param("sha", CanonicalJson.sha256(json, definition))
                .param("nameEn", definition.path("nameEn").asString(r.code))
                .param("nameAr", definition.path("nameAr").asString(r.code)).param("id", id).update();
        audit.recordForEntity(entity.id(), "ruleset.draft_edited", "posting_ruleset", id.toString(),
                "Edited the draft ruleset " + r.code + " v" + r.versionNo, Map.of("from", r.state));
        return detail(id, null);
    }

    // ------------------------------------------------------------------ P3

    @Transactional
    public PostingRulesetDetail transition(UUID id, Integer expectedVersion, RulesetTransitionRequest request) {
        LegalEntity entity = entities.requireEntity();
        Row r = lockRow(id, entity.id(), expectedVersion);
        String to = request == null ? null : request.to();
        if ("SIMULATED".equals(to) && "CUSTOM".equals(r.kind)
                && (r.state.equals("DRAFT") || r.state.equals("SIMULATED"))) {
            if (request.periodId() == null) {
                throw DomainException.badRequest("invalid_request", "periodId is required.");
            }
            ObjectNode result = simulate(entity, r, request.periodId());
            boolean ok = result.path("failedEvents").isEmpty();
            ObjectNode stored = result.deepCopy();
            stored.remove("sample");
            jdbc.sql("""
                            update posting.posting_ruleset
                            set simulation = cast(:sim as jsonb), simulated_definition_sha256 = :sha,
                                simulated_period_id = :period, simulated_at = :now, simulated_by = :by,
                                state = :state, version = version + 1
                            where id = :id
                            """)
                    .param("sim", json.writeValueAsString(stored)).param("sha", r.sha).param("period", request.periodId())
                    .param("now", now()).param("by", user.userId()).param("state", ok ? "SIMULATED" : "DRAFT")
                    .param("id", id).update();
            audit.recordForEntity(entity.id(), "ruleset.simulated", "posting_ruleset", id.toString(),
                    "Simulated " + r.code + " v" + r.versionNo + " over " + result.path("periodCode").asString(),
                    Map.of("events", result.path("events").asInt(), "changedEvents",
                            result.path("changedEvents").asInt(), "failedEvents", result.path("failedEvents").size()));
            return detail(id, result);
        }
        if ("PROPOSED".equals(to) && r.state.equals("SIMULATED")) {
            if (!r.sha.equals(r.simulatedSha)) {
                throw DomainException.conflict("simulation_stale", "The definition changed since its simulation.");
            }
            String reason = request.reason() == null ? "" : request.reason().strip();
            if (request.effectiveFrom() == null || reason.length() < 5 || reason.length() > 500) {
                throw DomainException.badRequest("invalid_request", "effectiveFrom and a reason (5..500) are required.");
            }
            try {
                jdbc.sql("""
                                update posting.posting_ruleset
                                set state = 'PROPOSED', effective_from = :from, proposal_reason = :reason,
                                    proposed_by = :by, proposed_at = :now, version = version + 1
                                where id = :id
                                """)
                        .param("from", request.effectiveFrom()).param("reason", reason).param("by", user.userId())
                        .param("now", now()).param("id", id).update();
            } catch (DataAccessException e) {
                String rule = effectiveDateRule(e);
                if (rule != null) {
                    throw new DomainException("ruleset_effective_date", rule.equals("retroactive")
                            ? "The effective date falls in a closed period." : "The effective date overlaps the active version.",
                            HttpStatus.CONFLICT, Map.of("rule", rule));
                }
                throw e;
            }
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("rulesetId", id.toString());
            payload.put("code", r.code);
            payload.put("versionNo", r.versionNo);
            payload.put("effectiveFrom", request.effectiveFrom().toString());
            payload.put("definitionSha256", r.sha);
            payload.put("reason", reason);
            OpenApproval open = new OpenApproval(entity.id(), ApprovalSubjectTypes.RULESET_ACTIVATION, id,
                    user.userId(), null, "Activate ruleset " + r.code + " v" + r.versionNo + " from "
                    + request.effectiveFrom(), json.valueToTree(payload));
            ApprovalRef ref;
            try {
                ref = approvals.openForReview(open);
            } catch (UnsupportedOperationException e) {
                ref = approvals.open(open);
            }
            jdbc.sql("update posting.posting_ruleset set approval_request_id = :a where id = :id")
                    .param("a", ref.requestId()).param("id", id).update();
            audit.recordForEntity(entity.id(), "ruleset.proposed", "posting_ruleset", id.toString(),
                    "Proposed " + r.code + " v" + r.versionNo, Map.of("effectiveFrom",
                            request.effectiveFrom().toString(), "approvalRequestId", ref.requestId().toString()));
            return detail(id, null);
        }
        throw new DomainException("illegal_transition", "The ruleset is " + r.state + " and cannot move to " + to + ".",
                HttpStatus.CONFLICT, Map.of("from", r.state, "to", String.valueOf(to)));
    }

    /** MZ023's {@code rule} detail member, or null. */
    static String effectiveDateRule(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof java.sql.SQLException sql && "MZ023".equals(sql.getSQLState())) {
                String m = String.valueOf(sql.getMessage());
                return m.contains("retroactive") ? "retroactive" : "overlap";
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ simulation

    private record Acc(UUID id, String code, String nameEn, String nameAr, String systemKey) {
    }

    private record Ev(UUID id, String type, String key, LocalDate date, String module, String sourceType, UUID sourceId,
            JsonNode payload, int generation, UUID journalId) {
    }

    ObjectNode simulate(LegalEntity entity, Row r, UUID periodId) {
        Map<String, Object> period = jdbc.sql("""
                        select code, start_date, end_date from ledger.fiscal_period where id = :id and entity_id = :e
                        """).param("id", periodId).param("e", entity.id()).query().listOfRows().stream().findFirst()
                .orElseThrow(() -> DomainException.notFound("fiscal_period", periodId));
        int count = jdbc.sql("""
                        select count(*) from ledger.business_event
                        where entity_id = :e and status = 'POSTED' and document_date between :from and :to
                        """).param("e", entity.id()).param("from", period.get("start_date"))
                .param("to", period.get("end_date")).query(Integer.class).single();
        if (count > MAX_SIMULATED_EVENTS) {
            throw new DomainException("simulation_too_large", "The period has " + count + " events; at most "
                    + MAX_SIMULATED_EVENTS + " are simulated.", HttpStatus.UNPROCESSABLE_CONTENT, Map.of("events", count));
        }
        List<Ev> events = jdbc.sql("""
                        select e.id, e.event_type, e.event_key, e.document_date, e.source_module, e.source_type,
                               e.source_id, e.payload::text as payload,
                               (select max(j.generation) from ledger.journal j where j.business_event_id = e.id) as gen,
                               (select j.id from ledger.journal j where j.business_event_id = e.id
                                order by j.generation desc limit 1) as journal_id
                        from ledger.business_event e
                        where e.entity_id = :e and e.status = 'POSTED' and e.document_date between :from and :to
                        order by e.created_at, e.id
                        """).param("e", entity.id()).param("from", period.get("start_date"))
                .param("to", period.get("end_date"))
                .query((rs, n) -> new Ev(rs.getObject("id", UUID.class), rs.getString("event_type"),
                        rs.getString("event_key"), rs.getObject("document_date", LocalDate.class),
                        rs.getString("source_module"), rs.getString("source_type"),
                        rs.getObject("source_id", UUID.class), json.readTree(rs.getString("payload")),
                        rs.getObject("gen") == null ? 1 : ((Number) rs.getObject("gen")).intValue(),
                        rs.getObject("journal_id", UUID.class)))
                .list();
        Map<UUID, Acc> byId = new HashMap<>();
        Map<String, Acc> byCode = new HashMap<>();
        Map<String, Acc> byKey = new HashMap<>();
        jdbc.sql("select id, code, name_en, name_ar, system_key from ledger.account where entity_id = :e")
                .param("e", entity.id()).query(rs -> {
                    Acc a = new Acc(rs.getObject("id", UUID.class), rs.getString("code"), rs.getString("name_en"),
                            rs.getString("name_ar"), rs.getString("system_key"));
                    byId.put(a.id(), a);
                    byCode.put(a.code(), a);
                    if (a.systemKey() != null) {
                        byKey.put(a.systemKey(), a);
                    }
                });
        RulesetComposer.Effective override = new RulesetComposer.Effective(r.id, r.versionNo, r.sha, r.definition);
        Map<UUID, long[]> tb = new TreeMap<>(); // account -> live debit, live credit, sim debit, sim credit
        ArrayNode failed = json.createArrayNode();
        ArrayNode sample = json.createArrayNode();
        int changed = 0;
        for (Ev e : events) {
            Map<UUID, Long> live = new TreeMap<>();
            Map<String, long[]> rates = new HashMap<>();
            if (e.journalId() != null) {
                jdbc.sql("""
                                select account_id, txn_currency, txn_amount_minor, functional_amount_minor
                                from ledger.posting where journal_id = :j
                                """).param("j", e.journalId()).query(rs -> {
                            live.merge(rs.getObject("account_id", UUID.class), rs.getLong("functional_amount_minor"),
                                    Long::sum);
                            long[] rt = rates.computeIfAbsent(rs.getString("txn_currency"), k -> new long[2]);
                            rt[0] += Math.abs(rs.getLong("txn_amount_minor"));
                            rt[1] += Math.abs(rs.getLong("functional_amount_minor"));
                        });
            }
            Map<UUID, Long> sim = new TreeMap<>();
            JournalComposer.EventToPost toPost = new JournalComposer.EventToPost(e.id(), entity.id(),
                    entity.functionalCurrency(), e.type(), e.key(), e.date(), e.module(), e.sourceType(), e.sourceId(),
                    e.payload(), e.generation());
            String error = null;
            switch (composer.compose(toPost, override)) {
                case JournalComposer.Post post -> {
                    for (LineDraft l : post.journal().lines()) {
                        Acc a = account(l.account(), byId, byCode, byKey);
                        if (a == null) {
                            error = "account_not_found: " + l.account();
                            break;
                        }
                        sim.merge(a.id(), functional(l, entity.functionalCurrency(), rates), Long::sum);
                    }
                }
                case JournalComposer.ReverseEvent ignored -> sim.putAll(live);
                case JournalComposer.NothingToPost ignored -> {
                }
                case JournalComposer.Rejected rejected -> error = rejected.code() + ": " + rejected.message();
            }
            if (error != null) {
                ObjectNode f = failed.addObject();
                f.put("businessEventId", e.id().toString());
                f.put("eventType", e.type());
                f.put("eventKey", e.key());
                f.put("error", error);
                continue;
            }
            live.forEach((acc, v) -> add(tb, acc, v, 0));
            sim.forEach((acc, v) -> add(tb, acc, v, 2));
            if (!net(live).equals(net(sim))) {
                changed++;
                if (sample.size() < SAMPLE) {
                    ObjectNode s = sample.addObject();
                    s.put("businessEventId", e.id().toString());
                    s.put("eventKey", e.key());
                    s.set("liveLines", lines(live, byId));
                    s.set("simulatedLines", lines(sim, byId));
                }
            }
        }
        ObjectNode result = json.createObjectNode();
        result.put("rulesetId", r.id.toString());
        result.put("periodId", periodId.toString());
        result.put("periodCode", String.valueOf(period.get("code")));
        result.put("definitionSha256", r.sha);
        result.put("events", events.size());
        result.put("changedEvents", changed);
        result.put("unchangedEvents", events.size() - changed - failed.size());
        result.set("failedEvents", failed);
        ArrayNode accounts = result.putArray("accounts");
        tb.forEach((acc, v) -> {
            long diff = (v[2] - v[3]) - (v[0] - v[1]);
            if (diff == 0) {
                return;
            }
            Acc a = byId.get(acc);
            ObjectNode o = accounts.addObject();
            o.put("accountId", acc.toString());
            o.put("accountCode", a == null ? null : a.code());
            o.put("nameEn", a == null ? null : a.nameEn());
            o.put("nameAr", a == null ? null : a.nameAr());
            o.put("liveDebitMinor", v[0]);
            o.put("liveCreditMinor", v[1]);
            o.put("simulatedDebitMinor", v[2]);
            o.put("simulatedCreditMinor", v[3]);
            o.put("differenceMinor", diff);
        });
        result.set("sample", sample);
        return result;
    }

    private static Map<UUID, Long> net(Map<UUID, Long> m) {
        Map<UUID, Long> out = new TreeMap<>();
        m.forEach((k, v) -> {
            if (v != 0) {
                out.put(k, v);
            }
        });
        return out;
    }

    private static void add(Map<UUID, long[]> tb, UUID acc, long v, int offset) {
        long[] row = tb.computeIfAbsent(acc, k -> new long[4]);
        if (v >= 0) {
            row[offset] += v;
        } else {
            row[offset + 1] += -v;
        }
    }

    private ArrayNode lines(Map<UUID, Long> m, Map<UUID, Acc> byId) {
        ArrayNode out = json.createArrayNode();
        m.forEach((acc, v) -> {
            if (v != 0) {
                ObjectNode o = out.addObject();
                o.put("accountId", acc.toString());
                o.put("accountCode", byId.containsKey(acc) ? byId.get(acc).code() : null);
                o.put("amountMinor", v);
            }
        });
        return out;
    }

    private static Acc account(AccountRef ref, Map<UUID, Acc> byId, Map<String, Acc> byCode, Map<String, Acc> byKey) {
        return switch (ref) {
            case JournalComposer.BySystemKey k -> byKey.get(k.systemKey());
            case JournalComposer.ByCode c -> byCode.get(c.code());
            case JournalComposer.ById i -> byId.get(i.accountId());
        };
    }

    /**
     * The simulated functional amount: the rule's functional amount, the amount itself in the functional currency, else
     * the live journal's average rate of that currency (decision: the simulation never reads the rate table; carrying
     * lines and their trading legs are not simulated).
     */
    static long functional(LineDraft l, String functionalCurrency, Map<String, long[]> rates) {
        if (l.functionalAmountMinor() != null) {
            return l.functionalAmountMinor();
        }
        if (Objects.equals(l.currency(), functionalCurrency)) {
            return l.amountMinor();
        }
        long[] rt = rates.get(l.currency());
        if (rt == null || rt[0] == 0) {
            return 0;
        }
        return BigDecimal.valueOf(l.amountMinor()).multiply(BigDecimal.valueOf(rt[1]))
                .divide(BigDecimal.valueOf(rt[0]), 0, RoundingMode.HALF_EVEN).longValueExact();
    }

    // ------------------------------------------------------------------ RULESET_ACTIVATION

    @Override
    public String subjectType() {
        return ApprovalSubjectTypes.RULESET_ACTIVATION;
    }

    @Override
    public Permission defaultPermission() {
        return Permission.APPROVALS_FINAL;
    }

    @Override
    public void beforeDecision(ApprovalRequestView request, UUID deciderId, ApprovalDecision decision) {
        Row r = row(request.subjectId(), request.entityId());
        if (!"PROPOSED".equals(r.state) || !r.sha.equals(request.payload().path("definitionSha256").asString())) {
            throw DomainException.conflict("ruleset_changed", "The ruleset is no longer the proposed version.");
        }
    }

    @Override
    public void onApproved(ApprovalRequestView request, UUID finalApproverId) {
        Row r = row(request.subjectId(), request.entityId());
        LocalDate from = jdbc.sql("select effective_from from posting.posting_ruleset where id = :id")
                .param("id", r.id).query(LocalDate.class).single();
        List<UUID> previous = jdbc.sql("""
                        select id from posting.posting_ruleset
                        where entity_id = :e and purpose = :p and state = 'ACTIVE' and id <> :id
                          and effective_from < :from and effective_to is null
                        for update
                        """).param("e", r.entityId).param("p", r.purpose).param("id", r.id).param("from", from)
                .query(UUID.class).list();
        for (UUID p : previous) {
            jdbc.sql("""
                            update posting.posting_ruleset set state = 'SUPERSEDED', effective_to = :to,
                                   version = version + 1
                            where id = :id
                            """).param("to", from.minusDays(1)).param("id", p).update();
        }
        jdbc.sql("""
                        update posting.posting_ruleset set state = 'ACTIVE', approved_by = :by, approved_at = :now,
                               version = version + 1
                        where id = :id
                        """).param("by", finalApproverId).param("now", now()).param("id", r.id).update();
        List<UUID> periods = jdbc.sql("""
                        select id from ledger.fiscal_period
                        where entity_id = :e and kind = 'REGULAR' and status = 'OPEN' and end_date >= :from
                        order by start_date
                        """).param("e", r.entityId).param("from", from).query(UUID.class).list();
        for (UUID period : periods) {
            jobs.enqueueOnce(REPOST_JOB, "repost:" + r.id + ":" + period, new RepostPeriod(r.entityId, r.id, period));
        }
        audit.recordForEntity(r.entityId, "ruleset.activated", "posting_ruleset", r.id.toString(),
                "Activated " + r.code + " v" + r.versionNo + " from " + from,
                Map.of("effectiveFrom", from.toString(), "superseded", previous.stream().map(UUID::toString).toList(),
                        "repostPeriods", periods.size()));
    }

    @Override
    public void onRejected(ApprovalRequestView request, UUID deciderId, String reason) {
        jdbc.sql("""
                        update posting.posting_ruleset set state = 'REJECTED', effective_from = null, version = version + 1
                        where id = :id and state = 'PROPOSED'
                        """).param("id", request.subjectId()).update();
        audit.recordForEntity(request.entityId(), "ruleset.rejected", "posting_ruleset",
                request.subjectId().toString(), "Ruleset activation rejected",
                Map.of("reason", reason == null ? "" : reason));
    }

    // ------------------------------------------------------------------ repost job

    @Override
    public String type() {
        return REPOST_JOB;
    }

    @Override
    public void handle(JsonNode payload) {
        UUID entityId = UUID.fromString(payload.path("entityId").asString());
        UUID rulesetId = UUID.fromString(payload.path("rulesetId").asString());
        UUID periodId = UUID.fromString(payload.path("periodId").asString());
        LocalDate from = jdbc.sql("select effective_from from posting.posting_ruleset where id = :id")
                .param("id", rulesetId).query(LocalDate.class).single();
        int reposted = 0;
        int skipped = 0;
        int failed = 0;
        Set<Integer> guard = new HashSet<>();
        for (int round = 0; round < 1000; round++) {
            LedgerReposts.Result res = reposts.repostBatch(entityId, periodId, rulesetId, from, REPOST_BATCH);
            reposted += res.reposted();
            skipped += res.skippedClosed();
            failed += res.failed();
            if (res.reposted() == 0 || !guard.add(round)) {
                break;
            }
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("rulesetId", rulesetId.toString());
        data.put("periodId", periodId.toString());
        data.put("reposted", reposted);
        data.put("unchanged", 0);
        data.put("skippedClosed", skipped);
        data.put("failed", failed);
        audit.recordForEntity(entityId, "postingrules.repost_completed", "posting_ruleset", rulesetId.toString(),
                "Reposted " + reposted + " events", data);
    }

    // ------------------------------------------------------------------ rows

    static final class Row {
        UUID id;
        UUID entityId;
        String code;
        int versionNo;
        String kind;
        String purpose;
        String state;
        String countryPack;
        String sha;
        String simulatedSha;
        JsonNode definition;
        int version;
    }

    private static final String ROW_SQL = """
            select id, entity_id, code, version_no, kind, purpose, state, country_pack, definition_sha256,
                   simulated_definition_sha256, definition::text as definition, version
            from posting.posting_ruleset where id = :id and entity_id = :e""";

    private Row map(java.sql.ResultSet rs) throws java.sql.SQLException {
        Row r = new Row();
        r.id = rs.getObject("id", UUID.class);
        r.entityId = rs.getObject("entity_id", UUID.class);
        r.code = rs.getString("code");
        r.versionNo = rs.getInt("version_no");
        r.kind = rs.getString("kind");
        r.purpose = rs.getString("purpose");
        r.state = rs.getString("state");
        r.countryPack = rs.getString("country_pack");
        r.sha = rs.getString("definition_sha256");
        r.simulatedSha = rs.getString("simulated_definition_sha256");
        r.definition = json.readTree(rs.getString("definition"));
        r.version = rs.getInt("version");
        return r;
    }

    private Row row(UUID id, UUID entityId) {
        return jdbc.sql(ROW_SQL).param("id", id).param("e", entityId).query((rs, n) -> map(rs)).optional()
                .orElseThrow(() -> DomainException.notFound("posting_ruleset", id));
    }

    private Row lockRow(UUID id, UUID entityId, Integer expectedVersion) {
        Row r = jdbc.sql(ROW_SQL + " for update").param("id", id).param("e", entityId).query((rs, n) -> map(rs))
                .optional().orElseThrow(() -> DomainException.notFound("posting_ruleset", id));
        if (expectedVersion == null) {
            throw new DomainException("precondition_required", "If-Match is required.",
                    HttpStatus.PRECONDITION_REQUIRED);
        }
        if (expectedVersion != r.version) {
            throw new DomainException("stale_version", "The ruleset changed; reload and try again.",
                    HttpStatus.PRECONDITION_FAILED, Map.of("currentVersion", r.version));
        }
        return r;
    }

    private void parse(UUID entityId, JsonNode definition) {
        Set<String> keys = new HashSet<>(jdbc.sql("""
                        select system_key from ledger.account where entity_id = :e and system_key is not null
                        """).param("e", entityId).query(String.class).list());
        RulesetParser.Result result = RulesetParser.parse(definition, keys);
        if (!result.ok()) {
            throw invalid(result.errors());
        }
    }

    private static DomainException invalid(List<RulesetParser.ParseError> errors) {
        List<Map<String, Object>> list = new ArrayList<>();
        for (RulesetParser.ParseError e : errors) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("ruleId", e.ruleId());
            m.put("pointer", e.pointer());
            m.put("message", e.message());
            list.add(m);
        }
        return new DomainException("ruleset_invalid", "The ruleset does not parse (" + errors.size() + " errors).",
                HttpStatus.UNPROCESSABLE_CONTENT, Map.of("errors", list));
    }

    PostingRulesetDetail detail(UUID id, JsonNode simulationResult) {
        return jdbc.sql("""
                        select r.*, r.definition::text as def_text, r.simulation::text as sim_text
                        from posting.posting_ruleset r where r.id = :id
                        """).param("id", id).query((rs, n) -> new PostingRulesetDetail(
                        rs.getObject("id", UUID.class), rs.getString("code"), rs.getInt("version_no"),
                        rs.getString("kind"), rs.getString("purpose"), rs.getString("state"),
                        rs.getObject("effective_from", LocalDate.class), rs.getObject("effective_to", LocalDate.class),
                        json.readTree(rs.getString("def_text")), rs.getString("definition_sha256"),
                        rs.getObject("based_on_id", UUID.class),
                        rs.getString("sim_text") == null ? null : json.readTree(rs.getString("sim_text")),
                        rs.getString("simulated_definition_sha256"), rs.getObject("simulated_period_id", UUID.class),
                        rs.getObject("simulated_at", OffsetDateTime.class), rs.getString("proposal_reason"),
                        rs.getObject("proposed_by", UUID.class), rs.getObject("proposed_at", OffsetDateTime.class),
                        rs.getObject("approval_request_id", UUID.class), rs.getInt("version"), simulationResult))
                .single();
    }

    private OffsetDateTime now() {
        return OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }

    /** RulesetState is the source of the allowed moves; kept referenced for the state-machine test. */
    static boolean allowed(String from, String to) {
        return RulesetState.valueOf(from).canMoveTo(RulesetState.valueOf(to));
    }
}
