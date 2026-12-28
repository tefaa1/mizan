package app.mizan.platform.payees;

import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.party.PayeeBankAccounts;
import app.mizan.platform.security.Permission;
import app.mizan.platform.security.SessionUser;
import app.mizan.platform.tenancy.TenantContext;
import app.mizan.platform.web.DomainException;
import app.mizan.platform.web.Problems;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Supplier and employee master data (r2a 6.3 P2; {@code GET /api/parties?include=bankAccounts}). */
@Service
class PartyService {

    private static final Set<String> KINDS = Set.of("SUPPLIER", "EMPLOYEE");
    private static final String SELECT = """
            select id, kind, code, name_en, name_ar, tax_id, email, user_id, manager_user_id, settings::text as settings,
                   version
            from party
            """;

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final AuditLog audit;
    private final PayeeBankAccounts bankAccounts;

    PartyService(JdbcClient jdbc, JsonMapper json, AuditLog audit, PayeeBankAccounts bankAccounts) {
        this.jdbc = jdbc;
        this.json = json;
        this.audit = audit;
        this.bankAccounts = bankAccounts;
    }

    @Transactional(readOnly = true)
    public List<PartyDetail> list(String kind, boolean withBankAccounts) {
        UUID tenantId = TenantContext.require();
        List<PartyDetail> parties = jdbc.sql(SELECT + "where tenant_id = :t and (cast(:kind as text) is null or kind = :kind) order by code")
                .param("t", tenantId).param("kind", kind).query(this::row).list();
        if (!withBankAccounts) {
            return parties;
        }
        List<PartyDetail> result = new ArrayList<>();
        for (PartyDetail p : parties) {
            result.add(withAccounts(p));
        }
        return result;
    }

    @Transactional(readOnly = true)
    public Optional<PartyDetail> find(UUID id) {
        return jdbc.sql(SELECT + "where tenant_id = :t and id = :id")
                .param("t", TenantContext.require()).param("id", id).query(this::row).optional().map(this::withAccounts);
    }

    /** Creates (ifNoneMatch "*") or updates (ifMatch) a SUPPLIER or EMPLOYEE party. */
    @Transactional
    public PartyDetail upsert(UUID id, String ifMatch, String ifNoneMatch, PartyUpsertRequest request) {
        UUID tenantId = TenantContext.require();
        String kind = request.kind() == null ? null : request.kind().strip();
        if (!KINDS.contains(kind)) {
            throw new DomainException("invalid_party_kind", "kind is SUPPLIER or EMPLOYEE.",
                    HttpStatus.UNPROCESSABLE_CONTENT);
        }
        if (request.code() == null || !request.code().strip().matches("^[A-Z0-9][A-Z0-9-]{1,31}$")
                || blank(request.nameEn()) || blank(request.nameAr())) {
            throw new DomainException("validation_failed", "code (A-Z, 0-9, dash), nameEn and nameAr are required.",
                    HttpStatus.UNPROCESSABLE_CONTENT);
        }
        Optional<PartyDetail> existing = jdbc.sql(SELECT + "where tenant_id = :t and id = :id for update")
                .param("t", tenantId).param("id", id).query(this::row).optional();
        boolean create = "*".equals(ifNoneMatch == null ? null : ifNoneMatch.strip());
        if (create && existing.isPresent()) {
            throw new DomainException("already_exists", "A party with this id exists.", HttpStatus.PRECONDITION_FAILED);
        }
        if (!create && existing.isEmpty()) {
            throw DomainException.notFound("Party", id);
        }
        String taxId = blank(request.taxId()) ? null : request.taxId().strip();
        if (taxId != null) {
            boolean taken = jdbc.sql("select count(*) from party where tenant_id = :t and tax_id = :tax and kind = :k and id <> :id")
                    .param("t", tenantId).param("tax", taxId).param("k", kind).param("id", id).query(Long.class)
                    .single() > 0;
            if (taken) {
                throw new DomainException("tax_id_taken", "Another party has this tax id.", HttpStatus.CONFLICT);
            }
        }
        ObjectNode settings = existing.map(p -> p.settings() == null ? json.createObjectNode()
                : (ObjectNode) p.settings().deepCopy()).orElseGet(json::createObjectNode);
        if (request.settings() != null && request.settings().isObject()) {
            JsonNode payables = request.settings().get("payables");
            if (payables != null) {
                validatePayables(payables);
            }
            String phoneOnFile = callbackPhone(settings);
            request.settings().properties().forEach(e -> settings.set(e.getKey(), e.getValue()));
            if (phoneOnFile != null && callbackPhone(settings) == null) {
                // a request that leaves the call-back number out does not erase it
                (settings.get("payables") instanceof ObjectNode o ? o : settings.putObject("payables"))
                        .put("callbackPhone", phoneOnFile);
            }
        }
        // omitted links stay as they are
        UUID userId = request.userId() != null ? request.userId() : existing.map(PartyDetail::userId).orElse(null);
        UUID managerUserId = request.managerUserId() != null ? request.managerUserId()
                : existing.map(PartyDetail::managerUserId).orElse(null);
        if (!blank(request.phone())) {
            settings.putObject("contact").put("phone", request.phone().strip());
        }
        try {
            if (create) {
                jdbc.sql("""
                                insert into party (id, tenant_id, kind, code, name_en, name_ar, tax_id, email, user_id,
                                                   manager_user_id, settings)
                                values (:id, :t, :kind, :code, :en, :ar, :tax, :email, :user, :manager,
                                        cast(:settings as jsonb))
                                """)
                        .params(params(id, tenantId, kind, request, taxId, settings, userId, managerUserId)).update();
                audit.record("party.created", "party", id.toString(), "Created " + kind.toLowerCase() + " "
                        + request.code().strip(), Map.of("kind", kind, "code", request.code().strip()));
            } else {
                PartyDetail before = existing.get();
                if (before.version() != Problems.ifMatchVersion(ifMatch)) {
                    throw Problems.staleVersion(before.version());
                }
                if (before.taxId() != null && !before.taxId().equals(taxId) && hasBills(id)) {
                    throw new DomainException("immutable", "The tax id cannot change once a bill exists.",
                            HttpStatus.CONFLICT, Map.of("field", "taxId"));
                }
                Map<String, Object> controls = controlChanges(before, settings, userId, managerUserId);
                jdbc.sql("""
                                update party set kind = :kind, code = :code, name_en = :en, name_ar = :ar, tax_id = :tax,
                                       email = :email, user_id = :user, manager_user_id = :manager,
                                       settings = cast(:settings as jsonb), version = version + 1
                                where tenant_id = :t and id = :id
                                """)
                        .params(params(id, tenantId, kind, request, taxId, settings, userId, managerUserId)).update();
                List<String> changed = new ArrayList<>();
                if (!before.code().equals(request.code().strip())) changed.add("code");
                if (!before.nameEn().equals(request.nameEn().strip())) changed.add("nameEn");
                if (!java.util.Objects.equals(before.taxId(), taxId)) changed.add("taxId");
                if (request.settings() != null) changed.add("settings");
                changed.addAll(controls.keySet());
                Map<String, Object> data = new LinkedHashMap<>();
                data.put("changed", changed);
                data.putAll(controls);
                audit.record("party.updated", "party", id.toString(), "Updated " + request.code().strip(), data);
            }
        } catch (DuplicateKeyException e) {
            throw new DomainException("party_code_taken", "Another party has this code.", HttpStatus.CONFLICT);
        }
        return find(id).orElseThrow();
    }

    /**
     * SEC-A3: three fields of a payee decide who controls a payment. The call-back number verifies a new bank account,
     * the user link opens the payee's portal, and the manager approves the employee's spending; changing one needs the
     * permission of that control, not the one that edits addresses. Returns field, old and new value for the audit log.
     */
    private Map<String, Object> controlChanges(PartyDetail before, ObjectNode settings, UUID userId,
            UUID managerUserId) {
        Map<String, Object> changes = new LinkedHashMap<>();
        String oldPhone = callbackPhone(before.settings());
        String newPhone = callbackPhone(settings);
        if (!java.util.Objects.equals(oldPhone, newPhone)) {
            requirePermission(Permission.BANKACCOUNTS_APPROVE, "callbackPhone");
            boolean pending = jdbc.sql("""
                            select exists (select 1 from party_bank_account where tenant_id = :t and party_id = :p
                                             and state in ('REQUESTED', 'VERIFIED'))""")
                    .param("t", TenantContext.require()).param("p", before.id()).query(Boolean.class).single();
            if (pending) {
                throw new DomainException("bank_change_pending", "A bank account of this payee waits for its call-back; "
                        + "the number cannot change until that is decided.", HttpStatus.CONFLICT,
                        Map.of("field", "callbackPhone"));
            }
            changes.put("callbackPhone", oldAndNew(oldPhone, newPhone));
        }
        if (!java.util.Objects.equals(before.userId(), userId)) {
            requirePermission(Permission.ADMIN_USERS, "userId");
            changes.put("userId", oldAndNew(before.userId(), userId));
        }
        if (!java.util.Objects.equals(before.managerUserId(), managerUserId)) {
            requirePermission(Permission.ADMIN_USERS, "managerUserId");
            changes.put("managerUserId", oldAndNew(before.managerUserId(), managerUserId));
        }
        return changes;
    }

    private static void requirePermission(Permission permission, String field) {
        if (!SessionUser.current().map(u -> u.hasPermission(permission)).orElse(false)) {
            throw new DomainException("missing_permission", "Changing " + field + " needs the " + permission.wire()
                    + " permission.", HttpStatus.FORBIDDEN, Map.of("permission", permission.wire(), "field", field));
        }
    }

    private static Map<String, Object> oldAndNew(Object before, Object after) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("from", before == null ? null : before.toString());
        m.put("to", after == null ? null : after.toString());
        return m;
    }

    private static String callbackPhone(JsonNode settings) {
        String phone = settings == null ? null : settings.path("payables").path("callbackPhone").asString(null);
        return blank(phone) ? null : phone.strip();
    }

    private boolean hasBills(UUID partyId) {
        Boolean exists = jdbc.sql("select to_regclass('payables.v_bill') is not null").query(Boolean.class).single();
        if (!Boolean.TRUE.equals(exists)) {
            return false;
        }
        return jdbc.sql("select count(*) from payables.v_bill where party_id = :p").param("p", partyId)
                .query(Long.class).single() > 0;
    }

    private static void validatePayables(JsonNode p) {
        List<String> errors = new ArrayList<>();
        if (p.has("priority") && (p.get("priority").asInt() < 1 || p.get("priority").asInt() > 9)) errors.add("priority");
        if (p.has("paymentTermsDays") && p.get("paymentTermsDays").asInt(-1) < 0) errors.add("paymentTermsDays");
        if (p.hasNonNull("termsBasis") && !Set.of("CALENDAR", "BUSINESS").contains(p.get("termsBasis").asString())) errors.add("termsBasis");
        if (p.hasNonNull("defaultMethod") && !Set.of("TRANSFER", "CHEQUE", "CASH", "CARD").contains(p.get("defaultMethod").asString())) errors.add("defaultMethod");
        if (p.hasNonNull("chequeDate") && !Set.of("DUE_DATE", "VALUE_DATE").contains(p.get("chequeDate").asString())) errors.add("chequeDate");
        if (p.hasNonNull("currency") && !p.get("currency").asString().matches("^[A-Z]{3}$")) errors.add("currency");
        if (!errors.isEmpty()) {
            throw new DomainException("validation_failed", "settings.payables is not valid: " + errors,
                    HttpStatus.UNPROCESSABLE_CONTENT, Map.of("fields", errors));
        }
    }

    private Map<String, Object> params(UUID id, UUID tenantId, String kind, PartyUpsertRequest r, String taxId,
            ObjectNode settings, UUID userId, UUID managerUserId) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("id", id);
        p.put("t", tenantId);
        p.put("kind", kind);
        p.put("code", r.code().strip());
        p.put("en", r.nameEn().strip());
        p.put("ar", r.nameAr().strip());
        p.put("tax", taxId);
        p.put("email", blank(r.email()) ? null : r.email().strip());
        p.put("user", userId);
        p.put("manager", managerUserId);
        p.put("settings", json.writeValueAsString(settings));
        return p;
    }

    private PartyDetail withAccounts(PartyDetail p) {
        if (!KINDS.contains(p.kind())) {
            return p;
        }
        return new PartyDetail(p.id(), p.kind(), p.code(), p.nameEn(), p.nameAr(), p.taxId(), p.email(), p.phone(),
                p.userId(), p.managerUserId(), p.active(), p.settings(),
                bankAccounts.list(p.id()).stream().map(BankAccountDto::of).toList(), p.version());
    }

    private PartyDetail row(ResultSet rs, int n) throws SQLException {
        JsonNode settings = json.readTree(rs.getString("settings"));
        String phone = settings.path("contact").path("phone").asString(null);
        return new PartyDetail(rs.getObject("id", UUID.class), rs.getString("kind"), rs.getString("code"),
                rs.getString("name_en"), rs.getString("name_ar"), rs.getString("tax_id"), rs.getString("email"), phone,
                rs.getObject("user_id", UUID.class), rs.getObject("manager_user_id", UUID.class), true, settings,
                List.of(), rs.getInt("version"));
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
