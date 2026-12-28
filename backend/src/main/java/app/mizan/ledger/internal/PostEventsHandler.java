package app.mizan.ledger.internal;

import app.mizan.ledger.BusinessEventStatus;
import app.mizan.ledger.BusinessEventTypes;
import app.mizan.ledger.JournalComposer;
import app.mizan.ledger.JournalComposer.Composition;
import app.mizan.ledger.JournalComposer.EventToPost;
import app.mizan.ledger.JournalKind;
import app.mizan.ledger.LedgerJobs;
import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.jobs.JobHandler;
import app.mizan.platform.jobs.JobQueue;
import app.mizan.platform.tenancy.TenantContext;
import app.mizan.platform.time.AppClock;
import app.mizan.platform.web.DomainException;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The posting worker, job {@code ledger.post-events} (docs/spec/ledger.md 9.1-9.3): takes the tenant's drain lock,
 * claims up to {@link #BATCH} PENDING events ({@code FOR UPDATE SKIP LOCKED}, oldest first), composes their journals
 * through the {@link JournalComposer} SPI and writes the whole batch with one statement inside a savepoint. When the
 * batch statement fails on a business rule, it falls back to one savepoint per event so that only the culprit FAILS.
 * Business failures mark the event FAILED with a sanitized {@code code: message}; anything else is rethrown and the job
 * retries. A full batch enqueues the next drain.
 */
@Component
class PostEventsHandler implements JobHandler {

    private static final Logger log = LoggerFactory.getLogger(PostEventsHandler.class);

    /** Events per batch (one transaction). */
    static final int BATCH = 200;

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final JournalComposer composer;
    private final PostingService posting;
    private final GoLiveFinisher goLive;
    private final JobQueue jobs;
    private final AppClock clock;
    private final AuditLog audit;
    private final PostedFeed postedFeed;

    PostEventsHandler(JdbcClient jdbc, JsonMapper json, JournalComposer composer, PostingService posting,
            GoLiveFinisher goLive, JobQueue jobs, AppClock clock, AuditLog audit,
            PostedFeed postedFeed) {
        this.jdbc = jdbc;
        this.json = json;
        this.composer = composer;
        this.posting = posting;
        this.goLive = goLive;
        this.jobs = jobs;
        this.clock = clock;
        this.audit = audit;
        this.postedFeed = postedFeed;
    }

    @Override
    public String type() {
        return LedgerJobs.POST_EVENTS;
    }

    @Override
    public void handle(JsonNode payload) {
        int claimed = drain(BATCH);
        if (claimed >= BATCH) {
            jobs.enqueue(LedgerJobs.POST_EVENTS, Map.of());
        }
    }

    /** One drain: claims and posts at most {@code limit} events; returns how many were claimed. */
    int drain(int limit) {
        UUID tenantId = TenantContext.require();
        jdbc.sql("select 1 from pg_advisory_xact_lock(hashtextextended(:name, 0))")
                .param("name", LedgerJobs.postEventsLockName(tenantId))
                .query().singleRow();
        List<EventToPost> events = claim(tenantId, limit);
        if (events.isEmpty()) {
            return 0;
        }
        Set<UUID> entities = new LinkedHashSet<>();
        events.forEach(e -> entities.add(e.entityId()));
        for (UUID entity : entities) {
            jdbc.sql("select 1 from pg_advisory_xact_lock_shared(hashtextextended(:name, 0))")
                    .param("name", LedgerJobs.numberJournalsLockName(entity))
                    .query().singleRow();
        }
        List<Planned> plans = new ArrayList<>(events.size());
        for (EventToPost event : events) {
            plans.add(new Planned(event, compose(event)));
        }
        Map<UUID, Outcome> outcomes = fastPath(tenantId, plans);
        if (outcomes == null) {
            outcomes = slowPath(tenantId, plans);
        } else {
            outcomes.forEach((id, outcome) -> mark(plans.stream().filter(p -> p.event.id().equals(id)).findFirst()
                    .orElseThrow().event, outcome));
        }
        Map<UUID, Integer> posted = new LinkedHashMap<>();
        Map<UUID, List<UUID>> feed = new LinkedHashMap<>();
        for (Planned plan : plans) {
            Outcome outcome = outcomes.get(plan.event.id());
            if (outcome != null && outcome.journalId != null) {
                posted.merge(plan.event.entityId(), 1, Integer::sum);
                if (LedgerJobs.PROFITABILITY_EVENT_TYPES.contains(plan.event.eventType())) {
                    feed.computeIfAbsent(plan.event.entityId(), k -> new ArrayList<>()).add(plan.event.id());
                }
            }
        }
        feed.forEach((entity, ids) -> jobs.enqueue(LedgerJobs.PROFITABILITY_EVENTS_POSTED,
                new app.mizan.ledger.EventsPosted(entity, ids)));
        posted.forEach((entity, journals) -> {
            jobs.enqueueOnce(LedgerJobs.NUMBER_JOURNALS, entity.toString(), new LedgerJobs.NumberJournals(entity));
            postedFeed.posted(tenantId, entity, journals);
        });
        return events.size();
    }

    // ------------------------------------------------------------------ steps

    private record Planned(EventToPost event, Composition composition) {
    }

    /** The result of one event: a journal, nothing to post, or a failure. */
    private record Outcome(UUID journalId, String failure, String nothingReason) {

        static Outcome posted(UUID journalId) {
            return new Outcome(journalId, null, null);
        }

        static Outcome nothing(String reason) {
            return new Outcome(null, null, reason == null ? "nothing to post" : reason);
        }

        static Outcome failed(String error) {
            return new Outcome(null, error, null);
        }
    }

    private List<EventToPost> claim(UUID tenantId, int limit) {
        return jdbc.sql("""
                        select e.id, e.entity_id, le.functional_currency, e.event_type, e.event_key, e.document_date,
                               e.source_module, e.source_type, e.source_id, e.payload::text as payload,
                               coalesce((select max(j.generation) from ledger.journal j
                                         where j.business_event_id = e.id), 0) + 1 as generation
                        from ledger.business_event e
                        join legal_entity le on le.id = e.entity_id
                        where e.tenant_id = :tenant and e.status = 'PENDING'
                        order by e.created_at, e.id
                        limit :limit
                        for update of e skip locked
                        """)
                .param("tenant", tenantId)
                .param("limit", limit)
                .query((rs, n) -> new EventToPost(rs.getObject("id", UUID.class), rs.getObject("entity_id", UUID.class),
                        rs.getString("functional_currency"), rs.getString("event_type"), rs.getString("event_key"),
                        rs.getObject("document_date", LocalDate.class), rs.getString("source_module"),
                        rs.getString("source_type"), rs.getObject("source_id", UUID.class),
                        json.readTree(rs.getString("payload")), rs.getInt("generation")))
                .list();
    }

    private Composition compose(EventToPost event) {
        try {
            return composer.compose(event);
        } catch (DomainException | IllegalArgumentException | ArithmeticException e) {
            return new JournalComposer.Rejected("compose_failed", String.valueOf(e.getMessage()));
        }
    }

    /** All events in one statement; null when the statement failed on a business rule (rolled back). */
    private Map<UUID, Outcome> fastPath(UUID tenantId, List<Planned> plans) {
        savepoint("post_batch");
        try {
            Map<UUID, Outcome> outcomes = run(tenantId, plans);
            release("post_batch");
            return outcomes;
        } catch (RuntimeException e) {
            if (businessError(e) == null) {
                throw e;
            }
            rollbackTo("post_batch");
            return null;
        }
    }

    /** One savepoint per event, in order; marks each event as it goes (a reversal may need its target POSTED). */
    private Map<UUID, Outcome> slowPath(UUID tenantId, List<Planned> plans) {
        Map<UUID, Outcome> outcomes = new LinkedHashMap<>();
        for (Planned plan : plans) {
            savepoint("post_event");
            Outcome outcome;
            try {
                outcome = run(tenantId, List.of(plan)).get(plan.event.id());
                release("post_event");
            } catch (RuntimeException e) {
                String error = businessError(e);
                if (error == null) {
                    throw e;
                }
                rollbackTo("post_event");
                outcome = Outcome.failed(error);
            }
            outcomes.put(plan.event.id(), outcome);
            mark(plan.event, outcome);
        }
        return outcomes;
    }

    /** Composes a batch, writes it and runs the go-live hook; per-event failures become FAILED outcomes. */
    private Map<UUID, Outcome> run(UUID tenantId, List<Planned> plans) {
        PostingService.Batch batch = posting.batch(tenantId);
        Map<UUID, PostingService.Item> items = new LinkedHashMap<>();
        Map<UUID, Outcome> outcomes = new LinkedHashMap<>();
        for (Planned plan : plans) {
            EventToPost e = plan.event;
            switch (plan.composition) {
                case JournalComposer.Post post -> {
                    JournalComposer.JournalDraft d = post.journal();
                    PostingService.Header header = new PostingService.Header(e.entityId(), d.journalKind(),
                            e.sourceModule(), e.sourceType(), e.sourceId(), e.id(), e.generation(), d.rulesetId(),
                            d.rulesetVersion(), d.ruleId(), d.description(), e.documentDate(),
                            BusinessEventTypes.GO_LIVE_APPROVED.equals(e.eventType()), null);
                    items.put(e.id(), batch.add(header, d.lines(), e.eventKey()));
                }
                case JournalComposer.ReverseEvent reverse -> {
                    PostingService.Header header = new PostingService.Header(e.entityId(), JournalKind.REVERSAL,
                            e.sourceModule(), e.sourceType(), e.sourceId(), e.id(), e.generation(), null, null,
                            "reverse", reverse.description(), e.documentDate(), false, null);
                    items.put(e.id(), batch.addReversalOfEvent(header, reverse.targetEventKey()));
                }
                case JournalComposer.NothingToPost nothing -> outcomes.put(e.id(), Outcome.nothing(nothing.reason()));
                case JournalComposer.Rejected rejected -> outcomes.put(e.id(),
                        Outcome.failed(sanitize(rejected.code() + ": " + rejected.message())));
            }
        }
        batch.write();
        for (Planned plan : plans) {
            PostingService.Item item = items.get(plan.event.id());
            if (item == null) {
                continue;
            }
            if (item.failure().isPresent()) {
                outcomes.put(plan.event.id(), Outcome.failed(item.failure().get().lastError()));
                continue;
            }
            PostingService.PreparedJournal journal = item.journal().orElseThrow();
            UUID journalId = journal.id();
            if (item.header().opening()) {
                goLive.finish(plan.event.entityId(), journalId, journal.lines().size());
            }
            outcomes.put(plan.event.id(), Outcome.posted(journalId));
        }
        return outcomes;
    }

    private void mark(EventToPost event, Outcome outcome) {
        OffsetDateTime now = OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        boolean failed = outcome.failure != null;
        jdbc.sql("""
                        update ledger.business_event
                        set status = :status, attempts = attempts + 1, last_error = :error,
                            posted_at = case when :failed then null else cast(:now as timestamptz) end
                        where id = :id
                        """)
                .param("status", failed ? BusinessEventStatus.FAILED.name() : BusinessEventStatus.POSTED.name())
                .param("error", outcome.failure)
                .param("failed", failed)
                .param("now", now)
                .param("id", event.id())
                .update();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("eventType", event.eventType());
        data.put("eventKey", event.eventKey());
        data.put("generation", event.generation());
        if (failed) {
            data.put("code", outcome.failure.contains(":") ? outcome.failure.substring(0, outcome.failure.indexOf(":")) : outcome.failure);
            data.put("error", outcome.failure);
            audit.recordForEntity(event.entityId(), "ledger.business_event_failed", "business_event", event.id().toString(),
                    "Could not post " + event.eventKey(), data);
            log.info("Business event {} FAILED: {}", event.eventKey(), outcome.failure);
        } else {
            if (outcome.journalId != null) {
                data.put("journalId", outcome.journalId.toString());
            } else {
                data.put("nothingToPost", outcome.nothingReason);
            }
            audit.recordForEntity(event.entityId(), "ledger.business_event_posted", "business_event", event.id().toString(),
                    "Posted " + event.eventKey(), data);
        }
    }

    // ------------------------------------------------------------------ errors and savepoints

    /** The sanitized {@code code: message} of a business failure, or null when the error is technical (retry). */
    static String businessError(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof PostingException p) {
                return p.lastError();
            }
            if (t instanceof DomainException d) {
                return sanitize(d.code() + ": " + d.getMessage());
            }
        }
        String state = sqlState(e);
        if (state == null) {
            return null;
        }
        String code = switch (state) {
            case "MZ001" -> "period_closed";
            case "MZ002" -> "unbalanced_journal";
            case "MZ003" -> "open_item_would_cross_zero";
            case "MZ005" -> "journal_generation";
            case "MZ006" -> "already_reversed";
            case "MZ008" -> "immutable";
            case "23514" -> "constraint_violated";
            case "23503" -> "reference_missing";
            case "23505" -> "duplicate";
            case "22003" -> "amount_overflow";
            default -> null;
        };
        if (code == null) {
            return null;
        }
        String constraint = constraintName(e);
        if (constraint != null && constraint.startsWith("open_item_side")) {
            code = "open_item_would_cross_zero";
        }
        return sanitize(code + ": the database refused the journal (" + state
                + (constraint != null ? ", " + constraint : "") + ")");
    }

    static String sqlState(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof SQLException s && s.getSQLState() != null) {
                return s.getSQLState();
            }
        }
        return null;
    }

    private static final java.util.regex.Pattern CONSTRAINT = java.util.regex.Pattern.compile("constraint \"([a-z0-9_]+)\"");

    private static String constraintName(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof SQLException && t.getMessage() != null) {
                java.util.regex.Matcher m = CONSTRAINT.matcher(t.getMessage());
                if (m.find()) {
                    return m.group(1);
                }
            }
        }
        return null;
    }

    static String sanitize(String text) {
        String clean = text.replaceAll("[\\r\\n\\t]+", " ");
        return clean.length() <= 500 ? clean : clean.substring(0, 497) + "...";
    }

    private void savepoint(String name) {
        jdbc.sql("savepoint " + name).update();
    }

    private void release(String name) {
        jdbc.sql("release savepoint " + name).update();
    }

    private void rollbackTo(String name) {
        jdbc.sql("rollback to savepoint " + name).update();
    }

}
