package app.mizan.ledger.internal;

import app.mizan.ledger.LedgerJobs;
import app.mizan.ledger.LedgerNumbering;
import app.mizan.ledger.PeriodKind;
import app.mizan.ledger.PeriodStatus;
import app.mizan.ledger.Periods;
import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.time.AppClock;
import app.mizan.platform.web.DomainException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** {@link Periods} and {@link LedgerNumbering} (r2b 7.1, 11.1). */
@Service
class JdbcPeriods implements Periods, LedgerNumbering {

    private final JdbcClient jdbc;
    private final AppClock clock;
    private final AuditLog audit;
    private final PeriodCloser closer;
    private final PostingService posting;
    private final NumberJournalsHandler numbering;

    JdbcPeriods(JdbcClient jdbc, AppClock clock, AuditLog audit, PeriodCloser closer, PostingService posting,
            NumberJournalsHandler numbering) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.audit = audit;
        this.closer = closer;
        this.posting = posting;
        this.numbering = numbering;
    }

    @Override
    @Transactional
    public int numberNow(UUID entityId) {
        return numbering.number(entityId);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<PeriodView> find(UUID periodId) {
        return jdbc.sql(SELECT + " where id = :id").param("id", periodId).query((rs, n) -> view(rs)).optional();
    }

    @Override
    @Transactional
    public PeriodView softClose(UUID periodId, int expectedVersion, UUID actorId, String reason) {
        PeriodView p = lock(periodId, expectedVersion);
        refuseUnless(p, PeriodStatus.OPEN, PeriodStatus.SOFT_CLOSED);
        requireRegular(p);
        requireEarlierClosed(p);
        jdbc.sql("""
                        update ledger.fiscal_period set status = 'SOFT_CLOSED', soft_closed_at = :now, soft_closed_by = :by,
                               version = version + 1
                        where id = :id
                        """).param("now", now()).param("by", actorId).param("id", periodId).update();
        ensureThrough(p.entityId(), p.endDate().plusMonths(1));
        audit(p, "period.soft_closed", PeriodStatus.SOFT_CLOSED, reason, Map.of());
        return find(periodId).orElseThrow();
    }

    @Override
    @Transactional
    public Closed close(UUID periodId, int expectedVersion, UUID actorId, String reason) {
        PeriodView p = lock(periodId, expectedVersion);
        if (p.status() != PeriodStatus.SOFT_CLOSED && p.status() != PeriodStatus.REOPENED) {
            throw refused(p, PeriodStatus.CLOSED);
        }
        requireRegular(p);
        requireEarlierClosed(p);
        boolean recomputed = p.closeCount() > 0;
        numbering.number(p.entityId());
        int rows = closer.close(periodId, actorId);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("recomputed", recomputed);
        data.put("balanceRows", rows);
        audit(p, "period.closed", PeriodStatus.CLOSED, reason, data);
        return new Closed(find(periodId).orElseThrow(), rows, recomputed);
    }

    @Override
    @Transactional(readOnly = true)
    public void checkReopenable(UUID periodId) {
        PeriodView p = find(periodId).orElseThrow(() -> DomainException.notFound("fiscal_period", periodId));
        Boolean latest = jdbc.sql("select is_latest_closed from ledger.v_fiscal_period where id = :id")
                .param("id", periodId).query(Boolean.class).single();
        if (p.kind() == PeriodKind.REGULAR && !Boolean.TRUE.equals(latest)) {
            throw new DomainException("not_latest_closed", "Only the latest CLOSED period can be reopened.",
                    HttpStatus.CONFLICT, Map.of("periodId", periodId));
        }
        if (p.kind() == PeriodKind.OPENING) {
            throw new DomainException("opening_period", "The OPENING period is never reopened.", HttpStatus.CONFLICT,
                    Map.of("periodId", periodId));
        }
    }

    @Override
    @Transactional
    public PeriodView reopen(UUID periodId, int expectedVersion, UUID actorId, String reason) {
        PeriodView p = lock(periodId, expectedVersion);
        refuseUnless(p, PeriodStatus.CLOSED, PeriodStatus.REOPENED);
        checkReopenable(periodId);
        jdbc.sql("""
                        update ledger.fiscal_period set status = 'REOPENED', reopened_at = :now, reopened_by = :by,
                               version = version + 1
                        where id = :id
                        """).param("now", now()).param("by", actorId).param("id", periodId).update();
        audit(p, "period.reopened", PeriodStatus.REOPENED, reason, Map.of());
        return find(periodId).orElseThrow();
    }

    @Override
    @Transactional
    public void ensureThrough(UUID entityId, LocalDate date) {
        YearMonth target = YearMonth.from(date);
        YearMonth last = jdbc.sql("""
                        select max(start_date) from ledger.fiscal_period where entity_id = :entity and kind = 'REGULAR'
                        """).param("entity", entityId).query(LocalDate.class).optional().map(YearMonth::from)
                .orElse(target);
        for (YearMonth m = last.plusMonths(1); !m.isAfter(target); m = m.plusMonths(1)) {
            posting.createPeriod(entityId, m);
        }
        if (jdbc.sql("select count(*) from ledger.fiscal_period where entity_id = :e and code = :c")
                .param("e", entityId).param("c", target.toString()).query(Integer.class).single() == 0) {
            posting.createPeriod(entityId, target);
        }
    }

    // ------------------------------------------------------------------ helpers

    private static final String SELECT = """
            select id, entity_id, code, kind, status, start_date, end_date, version, close_count
            from ledger.fiscal_period""";

    private static PeriodView view(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new PeriodView(rs.getObject("id", UUID.class), rs.getObject("entity_id", UUID.class),
                rs.getString("code"), PeriodKind.valueOf(rs.getString("kind")),
                PeriodStatus.valueOf(rs.getString("status")), rs.getObject("start_date", LocalDate.class),
                rs.getObject("end_date", LocalDate.class), rs.getInt("version"), rs.getInt("close_count"));
    }

    /** Close lock, numbering lock, row lock, version compare (r2b 7.1 lock order). */
    private PeriodView lock(UUID periodId, int expectedVersion) {
        UUID entityId = jdbc.sql("select entity_id from ledger.fiscal_period where id = :id").param("id", periodId)
                .query(UUID.class).optional().orElseThrow(() -> DomainException.notFound("fiscal_period", periodId));
        jdbc.sql("select 1 from pg_advisory_xact_lock(hashtextextended(:name, 0))")
                .param("name", "close:" + entityId).query().singleRow();
        jdbc.sql("select 1 from pg_advisory_xact_lock(hashtextextended(:name, 0))")
                .param("name", LedgerJobs.numberJournalsLockName(entityId)).query().singleRow();
        PeriodView p = jdbc.sql(SELECT + " where id = :id for update").param("id", periodId)
                .query((rs, n) -> view(rs)).single();
        if (p.version() != expectedVersion) {
            throw new DomainException("stale_version", "The period changed; reload and try again.",
                    HttpStatus.PRECONDITION_FAILED, Map.of("currentVersion", p.version()));
        }
        return p;
    }

    private static void refuseUnless(PeriodView p, PeriodStatus from, PeriodStatus to) {
        if (p.status() != from) {
            throw refused(p, to);
        }
    }

    private static DomainException refused(PeriodView p, PeriodStatus to) {
        return new DomainException("period_transition_refused",
                "The period " + p.code() + " is " + p.status() + " and cannot move to " + to + ".", HttpStatus.CONFLICT,
                Map.of("from", p.status().name(), "to", to.name(), "rule", "illegal_transition"));
    }

    private static void requireRegular(PeriodView p) {
        if (p.kind() != PeriodKind.REGULAR) {
            throw new DomainException("opening_period", "The OPENING period is closed by the go-live only.",
                    HttpStatus.CONFLICT, Map.of("periodId", p.id()));
        }
    }

    private void requireEarlierClosed(PeriodView p) {
        int open = jdbc.sql("""
                        select count(*) from ledger.fiscal_period
                        where entity_id = :entity and kind = 'REGULAR' and start_date < :start and status <> 'CLOSED'
                        """).param("entity", p.entityId()).param("start", p.startDate()).query(Integer.class).single();
        if (open > 0) {
            throw new DomainException("earlier_period_not_closed", "An earlier period is not CLOSED yet.",
                    HttpStatus.CONFLICT, Map.of("periodId", p.id()));
        }
    }

    private void audit(PeriodView p, String action, PeriodStatus to, String reason, Map<String, Object> extra) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("code", p.code());
        data.put("from", p.status().name());
        data.put("to", to.name());
        if (reason != null) {
            data.put("reason", reason);
        }
        data.putAll(extra);
        audit.recordForEntity(p.entityId(), action, "fiscal_period", p.id().toString(),
                "Period " + p.code() + " " + p.status() + " -> " + to, data);
    }

    private OffsetDateTime now() {
        return OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
