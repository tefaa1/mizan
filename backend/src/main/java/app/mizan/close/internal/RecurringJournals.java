package app.mizan.close.internal;

import app.mizan.close.web.RecurringJournalDto;
import app.mizan.close.web.RecurringJournalLine;
import app.mizan.close.web.RecurringJournalRequest;
import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.entity.EntityMode;
import app.mizan.platform.entity.LegalEntities;
import app.mizan.platform.entity.LegalEntity;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.money.Currencies;
import app.mizan.platform.time.AppClock;
import app.mizan.platform.web.DomainException;
import app.mizan.platform.web.PageResponse;
import app.mizan.platform.web.Problems;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Recurring, accrual and depreciation journal templates (docs/spec/r2b.md 2.1, 6.4 C5-C7, 7.4). */
@Service
public class RecurringJournals {

    static final Pattern CODE = Pattern.compile("^[A-Z0-9-]{3,40}$");
    static final Set<String> KINDS = Set.of("RECURRING", "ACCRUAL", "DEPRECIATION");

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final AppClock clock;
    private final AuditLog audit;
    private final LegalEntities entities;

    RecurringJournals(JdbcClient jdbc, JsonMapper json, AppClock clock, AuditLog audit, LegalEntities entities) {
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
        this.audit = audit;
        this.entities = entities;
    }

    private OffsetDateTime now() {
        return OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }

    private static DomainException invalid(String code, String message) {
        return new DomainException(code, message, HttpStatus.UNPROCESSABLE_ENTITY);
    }

    @Transactional(readOnly = true)
    public PageResponse<RecurringJournalDto> list(UUID entityId, String state, int page, int size) {
        String where = " where r.entity_id = :e and (cast(:state as text) is null or r.state = cast(:state as text)) ";
        long total = jdbc.sql("select count(*) from close.v_recurring_journal r" + where).param("e", entityId)
                .param("state", state).query(Long.class).single();
        List<RecurringJournalDto> items = jdbc.sql("select r.* from close.v_recurring_journal r" + where
                        + " order by r.code, r.revision desc limit :limit offset :offset")
                .param("e", entityId).param("state", state).param("limit", size)
                .param("offset", PageResponse.offset(page, size))
                .query(this::dto).list();
        return PageResponse.of(items, page, size, total);
    }

    public RecurringJournalDto get(UUID entityId, UUID id) {
        return jdbc.sql("select r.* from close.v_recurring_journal r where r.id = :id and r.entity_id = :e")
                .param("id", id).param("e", entityId).query(this::dto).optional()
                .orElseThrow(() -> DomainException.notFound("recurring journal", id));
    }

    private RecurringJournalDto dto(ResultSet rs, int n) throws SQLException {
        UUID entity = rs.getObject("entity_id", UUID.class);
        List<RecurringJournalDto.Line> lines = new ArrayList<>();
        for (JsonNode l : json.readTree(rs.getString("lines"))) {
            String code = l.path("accountCode").asString();
            String name = jdbc.sql("select a.name_en from ledger.v_account a where a.entity_id = :e and a.code = :c")
                    .param("e", entity).param("c", code).query(String.class).optional().orElse(null);
            lines.add(new RecurringJournalDto.Line(code, name, l.path("side").asString(),
                    l.path("amountMinor").asLong(),
                    l.path("description").isString() ? l.path("description").asString() : null));
        }
        return new RecurringJournalDto(rs.getObject("id", UUID.class), rs.getString("code"), rs.getInt("revision"),
                rs.getString("name_en"), rs.getString("name_ar"), rs.getString("kind"), rs.getString("currency"),
                rs.getInt("day_of_period"), rs.getBoolean("auto_reverse"), lines, rs.getLong("total_minor"),
                rs.getObject("effective_from", LocalDate.class), rs.getObject("effective_to", LocalDate.class),
                rs.getString("state"), rs.getObject("created_by", UUID.class),
                rs.getObject("activated_by", UUID.class), rs.getInt("version"));
    }

    /** C6: a DRAFT; a known code makes revision n + 1 and retires older DRAFTs of the code. */
    @Transactional
    public RecurringJournalDto create(UUID entityId, RecurringJournalRequest r, UUID actorId) {
        LegalEntity entity = entities.find(entityId).orElseThrow(() -> DomainException.notFound("entity", entityId));
        if (r.code() == null || !CODE.matcher(r.code()).matches()) {
            throw invalid("invalid_code", "The code must be 3 to 40 capitals, digits or dashes.");
        }
        if (r.nameEn() == null || r.nameEn().isBlank() || r.nameAr() == null || r.nameAr().isBlank()) {
            throw invalid("invalid_name", "Give the English and Arabic names.");
        }
        if (r.kind() == null || !KINDS.contains(r.kind())) {
            throw invalid("invalid_kind", "kind is RECURRING, ACCRUAL or DEPRECIATION.");
        }
        if ("DEPRECIATION".equals(r.kind()) && entity.mode() != EntityMode.BOOKS) {
            throw new DomainException("books_mode_required", "Depreciation journals need Books mode.",
                    HttpStatus.CONFLICT);
        }
        if (r.currency() == null || !Currencies.isSupported(r.currency())) {
            throw invalid("unsupported_currency", "Unsupported currency " + r.currency());
        }
        if (r.dayOfPeriod() < 1 || r.dayOfPeriod() > 31) {
            throw invalid("invalid_day_of_period", "dayOfPeriod is 1 to 31.");
        }
        if (r.effectiveFrom() == null || r.effectiveTo() != null && r.effectiveTo().isBefore(r.effectiveFrom())) {
            throw invalid("invalid_effective_dates", "effectiveFrom is required and not after effectiveTo.");
        }
        List<RecurringJournalLine> in = r.lines() == null ? List.of() : r.lines();
        if (in.size() < 2 || in.size() > 20) {
            throw invalid("invalid_journal_lines", "A recurring journal has 2 to 20 lines.");
        }
        long debit = 0;
        long credit = 0;
        List<Map<String, Object>> lines = new ArrayList<>();
        for (RecurringJournalLine l : in) {
            if (l.amountMinor() <= 0 || !"DEBIT".equals(l.side()) && !"CREDIT".equals(l.side())) {
                throw invalid("invalid_journal_lines", "Each line has a side and a positive amount.");
            }
            record Account(String code, boolean postable, boolean control, boolean active) {
            }
            Account a = jdbc.sql("""
                            select a.code, a.is_postable, a.is_control, coalesce(a.is_active, true) as active
                            from ledger.v_account a where a.id = :id and a.entity_id = :e
                            """).param("id", l.accountId()).param("e", entityId)
                    .query((rs, n) -> new Account(rs.getString(1), rs.getBoolean(2), rs.getBoolean(3),
                            rs.getBoolean(4)))
                    .optional().orElseThrow(() -> invalid("account_not_postable", "Unknown account."));
            if (a.control()) {
                throw invalid("control_account_not_allowed", "Account " + a.code() + " is a control account.");
            }
            if (!a.postable() || !a.active()) {
                throw invalid("account_not_postable", "Account " + a.code() + " takes no postings.");
            }
            if ("DEBIT".equals(l.side())) {
                debit += l.amountMinor();
            } else {
                credit += l.amountMinor();
            }
            Map<String, Object> line = new java.util.LinkedHashMap<>();
            line.put("accountCode", a.code());
            line.put("side", l.side());
            line.put("amountMinor", l.amountMinor());
            if (l.description() != null) {
                line.put("description", l.description());
            }
            lines.add(line);
        }
        if (debit != credit) {
            throw invalid("unbalanced_journal_request", "Debits and credits differ.");
        }
        jdbc.sql("select 1 from pg_advisory_xact_lock(hashtextextended(:k, 0))")
                .param("k", "recurring:" + entityId + ":" + r.code()).query().singleRow();
        int revision = jdbc.sql("""
                        select coalesce(max(r.revision), 0) + 1 from close.v_recurring_journal r
                        where r.entity_id = :e and r.code = :c
                        """).param("e", entityId).param("c", r.code()).query(Integer.class).single();
        jdbc.sql("""
                        update close.recurring_journal
                        set state = 'RETIRED', retired_at = :now, version = version + 1
                        where entity_id = :e and code = :c and state = 'DRAFT'
                        """).param("now", now()).param("e", entityId).param("c", r.code()).update();
        UUID supersedes = jdbc.sql("""
                        select r.id from close.v_recurring_journal r
                        where r.entity_id = :e and r.code = :c and r.state = 'ACTIVE'
                        """).param("e", entityId).param("c", r.code()).query(UUID.class).optional().orElse(null);
        UUID id = Ids.newId();
        jdbc.sql("""
                        insert into close.recurring_journal (id, tenant_id, entity_id, code, revision, name_en, name_ar,
                                                             kind, currency, day_of_period, auto_reverse, lines,
                                                             total_minor, effective_from, effective_to,
                                                             supersedes_id, created_by, created_at)
                        select :id, l.tenant_id, l.id, :code, :revision, :nameEn, :nameAr, :kind, :currency, :day,
                               :autoReverse, cast(:lines as jsonb), :total, :from, :to, :supersedes, :by, :now
                        from legal_entity l where l.id = :e
                        """)
                .param("id", id).param("code", r.code()).param("revision", revision).param("nameEn", r.nameEn())
                .param("nameAr", r.nameAr()).param("kind", r.kind()).param("currency", r.currency())
                .param("day", r.dayOfPeriod()).param("autoReverse", r.autoReverse())
                .param("lines", json.writeValueAsString(lines)).param("total", debit)
                .param("from", r.effectiveFrom()).param("to", r.effectiveTo()).param("supersedes", supersedes)
                .param("by", actorId).param("now", now()).param("e", entityId)
                .update();
        audit.recordForEntity(entityId, "recurring.created", "recurring_journal", id.toString(),
                "Recurring journal " + r.code() + " revision " + revision, Map.of("code", r.code(),
                        "revision", revision));
        return get(entityId, id);
    }

    /** C7: ACTIVE (not by the creator; retires the ACTIVE revision) or RETIRED. */
    @Transactional
    public RecurringJournalDto transition(UUID entityId, UUID id, int expectedVersion, String to,
            LocalDate effectiveTo, UUID actorId) {
        RecurringJournalDto current = get(entityId, id);
        if (current.version() != expectedVersion) {
            throw Problems.staleVersion(current.version());
        }
        if ("ACTIVE".equals(to)) {
            if (!"DRAFT".equals(current.state())) {
                throw new DomainException("illegal_transition", "Only a DRAFT can be activated.", HttpStatus.CONFLICT);
            }
            if (current.createdBy().equals(actorId)) {
                throw new DomainException(java.net.URI.create("/problems/segregation-of-duties"),
                        "segregation_of_duties", "The maker cannot activate their own recurring journal.",
                        HttpStatus.CONFLICT, Map.of("rule", "self_activation"));
            }
            jdbc.sql("""
                            update close.recurring_journal
                            set state = 'RETIRED', retired_by = :by, retired_at = :now,
                                effective_to = greatest(effective_from, cast(:from as date) - 1), version = version + 1
                            where entity_id = :e and code = :c and state = 'ACTIVE'
                            """).param("by", actorId).param("now", now()).param("from", current.effectiveFrom())
                    .param("e", entityId).param("c", current.code()).update();
            jdbc.sql("""
                            update close.recurring_journal
                            set state = 'ACTIVE', activated_by = :by, activated_at = :now, version = version + 1
                            where id = :id
                            """).param("by", actorId).param("now", now()).param("id", id).update();
            audit.recordForEntity(entityId, "recurring.activated", "recurring_journal", id.toString(),
                    "Recurring journal " + current.code() + " activated", Map.of("revision", current.revision()));
        } else if ("RETIRED".equals(to)) {
            if ("RETIRED".equals(current.state())) {
                throw new DomainException("illegal_transition", "Already retired.", HttpStatus.CONFLICT);
            }
            jdbc.sql("""
                            update close.recurring_journal
                            set state = 'RETIRED', retired_by = :by, retired_at = :now,
                                effective_to = coalesce(cast(:to as date), effective_to,
                                                        greatest(effective_from, cast(:today as date))),
                                version = version + 1
                            where id = :id
                            """).param("by", actorId).param("now", now()).param("to", effectiveTo)
                    .param("today", clock.today()).param("id", id)
                    .update();
            audit.recordForEntity(entityId, "recurring.retired", "recurring_journal", id.toString(),
                    "Recurring journal " + current.code() + " retired", Map.of("revision", current.revision()));
        } else {
            throw invalid("invalid_transition_target", "to is ACTIVE or RETIRED.");
        }
        return get(entityId, id);
    }
}
