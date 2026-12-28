package app.mizan.payables.internal;

import app.mizan.platform.audit.Actor;
import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.entity.LegalEntities;
import app.mizan.platform.entity.LegalEntity;
import app.mizan.platform.party.Parties;
import app.mizan.platform.party.Party;
import app.mizan.platform.security.CurrentUser;
import app.mizan.platform.money.FunctionalAmounts;
import app.mizan.platform.security.Permission;
import app.mizan.platform.security.UserGrants;
import app.mizan.platform.security.SystemUsers;
import app.mizan.platform.tenancy.EntityScope;
import app.mizan.platform.tenancy.TenantContext;
import app.mizan.platform.time.AppClock;
import app.mizan.platform.web.DomainException;
import app.mizan.platform.web.Problems;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** What every payables service needs: SQL, the business date, the actor, audit, parties, numbering and JSON. */
@Component
class PaySupport {

    final JdbcClient jdbc;
    final AppClock clock;
    final AuditLog audit;
    final JsonMapper json;
    final Parties parties;
    final LegalEntities entities;
    private final CurrentUser currentUser;
    private final SystemUsers systemUsers;
    private final UserGrants grants;
    private final FunctionalAmounts functional;

    PaySupport(JdbcClient jdbc, AppClock clock, AuditLog audit, JsonMapper json, Parties parties,
            LegalEntities entities, CurrentUser currentUser, SystemUsers systemUsers, UserGrants grants,
            FunctionalAmounts functional) {
        this.grants = grants;
        this.functional = functional;
        this.jdbc = jdbc;
        this.clock = clock;
        this.audit = audit;
        this.json = json;
        this.parties = parties;
        this.entities = entities;
        this.currentUser = currentUser;
        this.systemUsers = systemUsers;
    }

    /** The application clock as a JDBC timestamp (payables never reads the database clock, SPEC 1.2). */
    java.sql.Timestamp now() {
        return java.sql.Timestamp.from(clock.instant());
    }

    LocalDate today() {
        return clock.today();
    }

    UUID tenantId() {
        return TenantContext.require();
    }

    /** The signed-in user (back office or portal), else the tenant's system user. */
    UUID userId() {
        if (currentUser.isAuthenticated()) {
            return currentUser.userId();
        }
        return EntityScope.portalUserId().orElseGet(systemUsers::id);
    }

    UUID systemUserId() {
        return systemUsers.id();
    }

    boolean has(Permission permission) {
        return currentUser.isAuthenticated() && currentUser.has(permission);
    }

    /** The delegation cap of the signed-in user on a money command, in the entity's functional currency (r2a 6.1). */
    void requireWithinCap(Permission permission, UUID entityId, long amountMinor, String currency) {
        grants.requireWithinCap(userId(), permission, entityId,
                functional.capAmount(entityId, amountMinor, currency, today()), today());
    }

    LegalEntity entity(UUID entityId) {
        return entities.find(entityId).orElseThrow(() -> DomainException.notFound("Legal entity", entityId));
    }

    Party party(UUID partyId) {
        return parties.find(partyId).orElseThrow(() -> DomainException.notFound("Party", partyId));
    }

    Optional<Party> findParty(UUID partyId) {
        return partyId == null ? Optional.empty() : parties.find(partyId);
    }

    /** {@code party.settings.payables} (empty object when absent). */
    JsonNode partyPayables(Party party) {
        JsonNode s = party.settings() == null ? null : party.settings().get("payables");
        return s == null || !s.isObject() ? json.createObjectNode() : s;
    }

    JsonNode entitySection(UUID entityId, String section) {
        JsonNode settings = entity(entityId).settings();
        JsonNode s = settings == null ? null : settings.get(section);
        return s == null || !s.isObject() ? json.createObjectNode() : s;
    }

    /**
     * The next document number {@code {PREFIX}-{entityCode}-{yyyy}-{seq:6}} (r2a 2.4 [D16]): max + 1 per entity, prefix
     * and year under a transaction advisory lock. {@code table} is the payables table holding the numbers.
     */
    String nextNumber(UUID entityId, String prefix, String table, LocalDate date) {
        String head = prefix + "-" + entity(entityId).code() + "-" + date.getYear() + "-";
        jdbc.sql("select pg_advisory_xact_lock(hashtext('payables.number:' || cast(:e as text) || ':' || :p))")
                .param("e", entityId).param("p", head).query(Object.class).single();
        // A portal session sees only its own rows (portal fence): the max is read across the entity, then the
        // session's principal kind is restored (both set_config calls are local to this transaction).
        String kind = jdbc.sql("select coalesce(current_setting('app.principal_kind', true), '')").query(String.class)
                .single();
        boolean portal = "portal".equals(kind);
        if (portal) {
            jdbc.sql("select set_config('app.principal_kind', 'staff', true)").query(String.class).single();
        }
        try {
            return head + String.format("%06d", maxNumber(entityId, table, head) + 1);
        } finally {
            if (portal) {
                jdbc.sql("select set_config('app.principal_kind', 'portal', true)").query(String.class).single();
            }
        }
    }

    private long maxNumber(UUID entityId, String table, String head) {
        String column = table.equals("payables.payment_voucher") ? null : "number";
        Long max;
        if (column == null) {
            max = jdbc.sql("""
                            select max(substring(v ->> 'number' from '([0-9]{6})$')::bigint)
                            from payables.payment p, jsonb_array_elements(p.vouchers) v
                            where p.entity_id = :e and v ->> 'number' like :head || '%'
                            """)
                    .param("e", entityId).param("head", head).query(Long.class).optional().orElse(null);
        } else {
            max = jdbc.sql("select max(substring(number from '([0-9]{6})$')::bigint) from " + table
                            + " where entity_id = :e and number like :head || '%'")
                    .param("e", entityId).param("head", head).query(Long.class).optional().orElse(null);
        }
        return max == null ? 0 : max;
    }

    void audit(UUID entityId, String action, String type, UUID id, String summary, Map<String, ?> data) {
        audit.recordForEntity(entityId, action, type, id.toString(), summary, data);
    }

    void auditSystem(UUID entityId, String action, String type, UUID id, String summary, Map<String, ?> data) {
        audit.recordForEntity(entityId, Actor.rule(), action, type, id.toString(), summary, data);
    }

    static Map<String, Object> data(Object... facts) {
        Map<String, Object> data = new LinkedHashMap<>();
        for (int i = 0; i + 1 < facts.length; i += 2) {
            Object v = facts[i + 1];
            data.put(facts[i].toString(), v instanceof UUID || v instanceof LocalDate || v instanceof Enum<?>
                    ? v.toString() : v);
        }
        return data;
    }

    String write(Object value) {
        return json.writeValueAsString(value);
    }

    JsonNode read(String value) {
        return value == null ? json.createObjectNode() : json.readTree(value);
    }

    ObjectNode object() {
        return json.createObjectNode();
    }

    ArrayNode array() {
        return json.createArrayNode();
    }

    static DomainException conflict(String code, String message, Map<String, ?> properties) {
        return new DomainException(code, message, HttpStatus.CONFLICT, properties);
    }

    static DomainException conflict(String code, String message) {
        return new DomainException(code, message, HttpStatus.CONFLICT);
    }

    static DomainException unprocessable(String code, String message, Map<String, ?> properties) {
        return new DomainException(code, message, HttpStatus.UNPROCESSABLE_CONTENT, properties);
    }

    static DomainException unprocessable(String code, String message) {
        return new DomainException(code, message, HttpStatus.UNPROCESSABLE_CONTENT);
    }

    static DomainException forbidden(String code, String message) {
        return DomainException.forbidden(code, message);
    }

    static DomainException illegal(String subject, String from, String to) {
        return conflict("illegal_transition", subject + " cannot move from " + from + " to " + to + ".",
                Map.of("from", from, "to", to));
    }

    /** 428/412 rules of R1: If-Match is required and must equal the row's version. */
    static void checkVersion(String ifMatch, int actual) {
        if (Problems.ifMatchVersion(ifMatch) != actual) {
            throw Problems.staleVersion(actual);
        }
    }

    /** HALF_UP of {@code value * bp / 10000} in exact integer arithmetic (non-negative values). */
    static long bp(long value, long bp) {
        long scaled = value * bp;
        long q = scaled / 10000;
        long r = Math.abs(scaled % 10000);
        return r * 2 >= 10000 ? q + Long.signum(scaled == 0 ? 1 : scaled) : q;
    }
}
