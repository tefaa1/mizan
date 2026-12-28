package app.mizan.banking.internal;

import app.mizan.banking.BankLineCategory;
import app.mizan.banking.BankRuleState;
import app.mizan.banking.BankRuleView;
import app.mizan.banking.BankRules;
import app.mizan.banking.NewBankRule;
import app.mizan.banking.RuleDirection;
import app.mizan.platform.audit.Actor;
import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.entity.EntityMode;
import app.mizan.platform.entity.LegalEntities;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.security.SystemUsers;
import app.mizan.platform.tenancy.TenantContext;
import app.mizan.platform.time.AppClock;
import app.mizan.platform.web.DomainException;
import app.mizan.platform.web.Problems;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Versioned bank rules (docs/spec/banking.md 3.2, 4.3, 9). */
@Service
class BankRuleService implements BankRules {

    static final String COLUMNS = """
            r.id, r.entity_id, r.code, r.rule_version, r.name, r.state, r.priority, r.money_account_id, r.direction,
            r.narration_any, r.reference_prefix, r.amount_min_minor, r.amount_max_minor, r.category,
            r.transfer_reference_prefix, r.created_by, r.created_at, r.activated_by, r.activated_at, r.superseded_at,
            r.version, r.coding::text as coding_json""";

    private static final Pattern CODE = Pattern.compile("^[A-Z0-9][A-Z0-9_-]{0,47}$");

    private final JdbcClient jdbc;
    private final AuditLog audit;
    private final AppClock clock;
    private final SystemUsers systemUsers;
    private final LegalEntities entities;
    private final Rematch rematch;

    BankRuleService(JdbcClient jdbc, AuditLog audit, AppClock clock, SystemUsers systemUsers, LegalEntities entities,
            Rematch rematch) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.clock = clock;
        this.systemUsers = systemUsers;
        this.entities = entities;
        this.rematch = rematch;
    }

    @Override
    @Transactional
    public BankRuleView createVersion(NewBankRule rule, UUID actorUserId) {
        UUID tenantId = TenantContext.require();
        if (!CODE.matcher(rule.code()).matches() || rule.name().isBlank()) {
            throw invalid("The code must be 1-48 capital letters, digits, - or _, and the name must not be blank.");
        }
        if (rule.priority() < 0 || rule.priority() > 10_000) {
            throw invalid("The priority must be 0-10000.");
        }
        List<String> tokens = RuleMatcher.normalizeTokens(rule.narrationAny());
        String prefix = blankToNull(rule.referencePrefix());
        String transferPrefix = blankToNull(rule.transferReferencePrefix());
        if (tokens.isEmpty() && prefix == null) {
            throw invalid("A bank rule needs a narration token or a reference prefix.");
        }
        if ((rule.amountMinMinor() != null && rule.amountMinMinor() < 0)
                || (rule.amountMaxMinor() != null && rule.amountMaxMinor() < 0)
                || (rule.amountMinMinor() != null && rule.amountMaxMinor() != null
                        && rule.amountMinMinor() > rule.amountMaxMinor())) {
            throw invalid("The amount range must be non-negative with the minimum at most the maximum.");
        }
        if ((rule.category() == BankLineCategory.OWN_TRANSFER) != (transferPrefix != null)) {
            throw invalid("transferReferencePrefix is required for OWN_TRANSFER and only there.");
        }
        RuleCoding.validate(rule.category(), rule.coding());
        if (rule.moneyAccountId() != null) {
            boolean exists = jdbc.sql("select count(*) from banking.money_account where id = :id and entity_id = :e")
                    .param("id", rule.moneyAccountId()).param("e", rule.entityId()).query(Long.class).single() > 0;
            if (!exists) {
                throw new DomainException("money_account_not_found", "The entity has no such money account.",
                        HttpStatus.NOT_FOUND);
            }
        }
        // one writer per code at a time: versions are numbered max + 1
        Sql.advisoryLock(jdbc, "banking:bank-rule:" + rule.entityId() + ":" + rule.code());
        boolean draftExists = jdbc.sql("""
                        select count(*) from banking.bank_rule where entity_id = :e and code = :code and state = 'DRAFT'
                        """)
                .param("e", rule.entityId()).param("code", rule.code()).query(Long.class).single() > 0;
        if (draftExists) {
            throw DomainException.conflict("bank_rule_draft_exists", "Rule " + rule.code()
                    + " already has a DRAFT version; activate it first.");
        }
        int ruleVersion = jdbc.sql("""
                        select coalesce(max(rule_version), 0) + 1 from banking.bank_rule
                        where entity_id = :e and code = :code
                        """)
                .param("e", rule.entityId()).param("code", rule.code()).query(Integer.class).single();
        UUID actor = actorUserId != null ? actorUserId : systemUsers.id();
        UUID id = Ids.newId();
        jdbc.sql("""
                        insert into banking.bank_rule (id, tenant_id, entity_id, code, rule_version, name, state,
                            priority, money_account_id, direction, narration_any, reference_prefix, amount_min_minor,
                            amount_max_minor, category, transfer_reference_prefix, created_by, created_at, coding)
                        values (:id, :tenant, :entity, :code, :ruleVersion, :name, 'DRAFT', :priority, :account,
                            :direction, cast(:tokens as text[]), :prefix, :min, :max, :category, :transferPrefix,
                            :createdBy, :now, cast(:coding as jsonb))
                        """)
                .param("id", id)
                .param("tenant", tenantId)
                .param("entity", rule.entityId())
                .param("code", rule.code())
                .param("ruleVersion", ruleVersion)
                .param("name", rule.name().strip())
                .param("priority", rule.priority())
                .param("account", rule.moneyAccountId())
                .param("direction", rule.direction().name())
                .param("tokens", Sql.textArray(tokens))
                .param("prefix", prefix)
                .param("min", rule.amountMinMinor())
                .param("max", rule.amountMaxMinor())
                .param("category", rule.category().name())
                .param("transferPrefix", transferPrefix)
                .param("createdBy", actor)
                .param("now", Sql.ts(clock.instant()))
                .param("coding", rule.coding() == null ? null : rule.coding().toString())
                .update();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("code", rule.code());
        data.put("ruleVersion", ruleVersion);
        data.put("category", rule.category().name());
        data.put("priority", rule.priority());
        data.put("narrationAny", tokens);
        data.put("referencePrefix", prefix);
        audit.recordForEntity(rule.entityId(), actorUserId == null ? Actor.system() : Actor.human(actorUserId),
                "bankrule.created", "bank_rule", id.toString(),
                "Created bank rule " + rule.code() + " version " + ruleVersion, data);
        return find(id).orElseThrow();
    }

    @Override
    @Transactional
    public BankRuleView activate(UUID ruleId, int expectedVersion, UUID actorUserId) {
        BankRuleView rule = jdbc.sql("select " + COLUMNS + " from banking.bank_rule r where r.id = :id for update")
                .param("id", ruleId)
                .query(BankRuleService::map)
                .optional()
                .orElseThrow(() -> DomainException.notFound("bank_rule", ruleId));
        if (rule.version() != expectedVersion) {
            throw Problems.staleVersion(rule.version());
        }
        if (rule.state() != BankRuleState.DRAFT) {
            throw DomainException.conflict("bank_rule_not_draft", "Only a DRAFT rule version can be activated; this "
                    + "one is " + rule.state() + ".");
        }
        if (rule.category() == BankLineCategory.SYSTEM_OF_RECORD) {
            EntityMode mode = entities.find(rule.entityId()).map(e -> e.mode()).orElse(null);
            if (mode != EntityMode.FINANCE_OPS) {
                throw DomainException.conflict("category_requires_finance_ops", "SYSTEM_OF_RECORD rules apply only "
                        + "to entities in Finance-ops mode.");
            }
        }
        if (rule.category() == BankLineCategory.CODED) {
            EntityMode mode = entities.find(rule.entityId()).map(e -> e.mode()).orElse(null);
            if (mode == EntityMode.FINANCE_OPS) {
                throw DomainException.conflict("mode_not_books", "CODED rules apply only to entities in Books mode.");
            }
        }
        UUID actor = actorUserId != null ? actorUserId : systemUsers.id();
        var now = Sql.ts(clock.instant());
        Optional<BankRuleView> previous = jdbc.sql("""
                        select %s from banking.bank_rule r
                        where r.entity_id = :e and r.code = :code and r.state = 'ACTIVE' for update
                        """.formatted(COLUMNS))
                .param("e", rule.entityId()).param("code", rule.code())
                .query(BankRuleService::map)
                .optional();
        previous.ifPresent(p -> jdbc.sql("""
                        update banking.bank_rule set state = 'SUPERSEDED', superseded_at = :now, version = version + 1
                        where id = :id
                        """)
                .param("now", now).param("id", p.id()).update());
        jdbc.sql("""
                        update banking.bank_rule
                        set state = 'ACTIVE', activated_by = :actor, activated_at = :now, version = version + 1
                        where id = :id
                        """)
                .param("actor", actor).param("now", now).param("id", ruleId).update();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("code", rule.code());
        data.put("ruleVersion", rule.ruleVersion());
        data.put("supersededVersion", previous.map(BankRuleView::ruleVersion).orElse(null));
        data.put("category", rule.category().name());
        audit.recordForEntity(rule.entityId(), actorUserId == null ? Actor.system() : Actor.human(actorUserId),
                "bankrule.activated", "bank_rule", ruleId.toString(),
                "Activated bank rule " + rule.code() + " version " + rule.ruleVersion(), data);
        rematch.entity(rule.entityId());
        return find(ruleId).orElseThrow();
    }

    @Override
    @Transactional(readOnly = true)
    public List<BankRuleView> list(UUID entityId) {
        return jdbc.sql("select " + COLUMNS + " from banking.bank_rule r where r.entity_id = :e "
                        + "order by r.code, r.rule_version desc")
                .param("e", entityId)
                .query(BankRuleService::map)
                .list();
    }

    @Transactional(readOnly = true)
    public Optional<BankRuleView> find(UUID ruleId) {
        return jdbc.sql("select " + COLUMNS + " from banking.bank_rule r where r.id = :id")
                .param("id", ruleId)
                .query(BankRuleService::map)
                .optional();
    }

    /** The entity's ACTIVE rules, by priority and code. */
    List<BankRuleView> active(UUID entityId) {
        return jdbc.sql("select " + COLUMNS + " from banking.bank_rule r where r.entity_id = :e and r.state = 'ACTIVE' "
                        + "order by r.priority, r.code")
                .param("e", entityId)
                .query(BankRuleService::map)
                .list();
    }

    private static DomainException invalid(String message) {
        return new DomainException("invalid_bank_rule", message, HttpStatus.UNPROCESSABLE_ENTITY);
    }

    private static String blankToNull(String text) {
        return text == null || text.isBlank() ? null : text.strip();
    }

    static BankRuleView map(ResultSet rs, int row) throws SQLException {
        Array tokens = rs.getArray("narration_any");
        List<String> narrationAny = tokens == null ? List.of() : Arrays.asList((String[]) tokens.getArray());
        return new BankRuleView(
                rs.getObject("id", UUID.class),
                rs.getObject("entity_id", UUID.class),
                rs.getString("code"),
                rs.getInt("rule_version"),
                rs.getString("name"),
                BankRuleState.valueOf(rs.getString("state")),
                rs.getInt("priority"),
                rs.getObject("money_account_id", UUID.class),
                RuleDirection.valueOf(rs.getString("direction")),
                narrationAny,
                rs.getString("reference_prefix"),
                Sql.nullableLong(rs, "amount_min_minor"),
                Sql.nullableLong(rs, "amount_max_minor"),
                BankLineCategory.valueOf(rs.getString("category")),
                rs.getString("transfer_reference_prefix"),
                rs.getObject("created_by", UUID.class),
                Sql.instant(rs, "created_at"),
                rs.getObject("activated_by", UUID.class),
                Sql.instant(rs, "activated_at"),
                Sql.instant(rs, "superseded_at"),
                rs.getInt("version"),
                RuleCoding.parse(rs.getString("coding_json")));
    }
}
