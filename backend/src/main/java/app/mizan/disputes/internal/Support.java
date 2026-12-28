package app.mizan.disputes.internal;

import app.mizan.platform.audit.Actor;
import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.party.Parties;
import app.mizan.platform.party.Party;
import app.mizan.platform.security.CurrentUser;
import app.mizan.platform.security.SystemUsers;
import app.mizan.platform.time.AppClock;
import app.mizan.platform.web.DomainException;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** What every disputes service needs: the business date, the actor, the audit trail, parties and JSON. */
@Component
class Support {

    final AppClock clock;
    final AuditLog audit;
    final JsonMapper json;
    final Parties parties;
    private final CurrentUser currentUser;
    private final SystemUsers systemUsers;

    Support(AppClock clock, AuditLog audit, JsonMapper json, Parties parties, CurrentUser currentUser,
            SystemUsers systemUsers) {
        this.clock = clock;
        this.audit = audit;
        this.json = json;
        this.parties = parties;
        this.currentUser = currentUser;
        this.systemUsers = systemUsers;
    }

    LocalDate today() {
        return clock.today();
    }

    /** The signed-in user, else (jobs, approvals without a request) the tenant's system user. */
    UUID userId() {
        return currentUser.isAuthenticated() ? currentUser.userId() : systemUsers.id();
    }

    UUID systemUserId() {
        return systemUsers.id();
    }

    Party provider(UUID partyId) {
        return parties.find(partyId).orElseThrow(() -> DomainException.notFound("Party", partyId));
    }

    String providerCode(UUID partyId) {
        return provider(partyId).code();
    }

    /** Audits as the current actor (user commands). */
    void audit(UUID entityId, String action, String type, UUID id, String summary, Map<String, ?> data) {
        audit.recordForEntity(entityId, action, type, id.toString(), summary, data);
    }

    /** Audits as a rule (detectors, response files, policy-driven transitions). */
    void auditRule(UUID entityId, String action, String type, UUID id, String summary, Map<String, ?> data) {
        audit.recordForEntity(entityId, Actor.rule(), action, type, id.toString(), summary, data);
    }

    /** {@code {from, to}} plus facts, for audit data. */
    static Map<String, Object> transition(Object from, Object to, Object... facts) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("from", from == null ? null : from.toString());
        data.put("to", to == null ? null : to.toString());
        for (int i = 0; i + 1 < facts.length; i += 2) {
            Object value = facts[i + 1];
            data.put(facts[i].toString(), value instanceof UUID || value instanceof LocalDate || value instanceof Enum<?>
                    ? value.toString() : value);
        }
        return data;
    }

    static DomainException conflict(String code, String message, Map<String, ?> properties) {
        return new DomainException(code, message, HttpStatus.CONFLICT, properties);
    }

    static DomainException unprocessable(String code, String message, Map<String, ?> properties) {
        return new DomainException(code, message, HttpStatus.UNPROCESSABLE_CONTENT, properties);
    }

    /** 412 when {@code expected} is not the row's version. */
    static void checkVersion(int expected, int actual) {
        if (expected != actual) {
            throw app.mizan.platform.web.Problems.staleVersion(actual);
        }
    }
}
