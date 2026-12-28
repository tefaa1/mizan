package app.mizan.platform.users;

import app.mizan.platform.approvals.ApprovalRef;
import app.mizan.platform.approvals.ApprovalSubjectTypes;
import app.mizan.platform.approvals.Approvals;
import app.mizan.platform.approvals.OpenApproval;
import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.entity.LegalEntities;
import app.mizan.platform.entity.LegalEntity;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.money.Money;
import app.mizan.platform.outbox.Outbox;
import app.mizan.platform.security.CurrentUser;
import app.mizan.platform.security.Permission;
import app.mizan.platform.security.Role;
import app.mizan.platform.security.SessionVersions;
import app.mizan.platform.tenancy.TenantContext;
import app.mizan.platform.time.AppClock;
import app.mizan.platform.web.DomainException;
import java.net.URI;
import java.sql.Array;
import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Users and role grants (PRODUCT 8.1, SPEC 3.4; state machine PENDING -> ACTIVE -> REVOKED). Nobody grants a role to
 * themselves (409 segregation of duties, backed by {@code role_grant_no_self_grant}). A role that carries an approval
 * or money permission is granted PENDING and needs the owner's approval (a ROLE_GRANT request, never auto-approved);
 * other roles are ACTIVE at once. Activations and revocations bump the grantee's session version, so their open
 * sessions end and the next sign-in carries the new permissions.
 */
@Service
class RoleGrantService {

    static final URI SOD_TYPE = URI.create("/problems/segregation-of-duties");

    private static final String GRANT_COLUMNS = """
            g.id, g.user_id, g.role, g.entity_ids, g.valid_from, g.valid_to, g.amount_cap_minor, g.granted_by,
            gb.display_name as granted_by_name, g.state, g.approval_request_id, g.created_at
            """;

    private final JdbcClient jdbc;
    private final Approvals approvals;
    private final AuditLog audit;
    private final SessionVersions versions;
    private final LegalEntities entities;
    private final AppClock clock;
    private final CurrentUser currentUser;
    private final JsonMapper json;

    private final Outbox outbox;
    private final app.mizan.platform.security.AuthProperties authProperties;

    RoleGrantService(JdbcClient jdbc, Approvals approvals, AuditLog audit, SessionVersions versions,
            LegalEntities entities, AppClock clock, CurrentUser currentUser, JsonMapper json,
            Outbox outbox, app.mizan.platform.security.AuthProperties authProperties) {
        this.outbox = outbox;
        this.authProperties = authProperties;
        this.jdbc = jdbc;
        this.approvals = approvals;
        this.audit = audit;
        this.versions = versions;
        this.entities = entities;
        this.clock = clock;
        this.currentUser = currentUser;
        this.json = json;
    }

    /** The tenant's users (not the platform's system user), each with their ACTIVE and PENDING grants. */
    @Transactional(readOnly = true)
    public List<UserDto> users() {
        UUID tenantId = TenantContext.require();
        List<RoleGrantDto> grants = jdbc.sql("select " + GRANT_COLUMNS + """
                        from role_grant g
                        join app_user gb on gb.id = g.granted_by
                        where g.tenant_id = :tenantId and g.state in ('ACTIVE', 'PENDING')
                        order by g.created_at, g.id
                        """)
                .param("tenantId", tenantId)
                .query(this::mapGrant)
                .list();
        Map<UUID, List<RoleGrantDto>> byUser = grants.stream()
                .collect(Collectors.groupingBy(RoleGrantDto::userId, LinkedHashMap::new, Collectors.toList()));
        return jdbc.sql("""
                        select id, persona_key, display_name, title, email, app, locale, active
                        from app_user
                        where tenant_id = :tenantId and persona_key <> 'system'
                        order by case app when 'backoffice' then 0 else 1 end, created_at, id
                        """)
                .param("tenantId", tenantId)
                .query((rs, n) -> {
                    UUID id = rs.getObject("id", UUID.class);
                    return new UserDto(id, rs.getString("persona_key"), rs.getString("display_name"),
                            rs.getString("title"), rs.getString("email"), rs.getString("app"),
                            rs.getString("locale"), rs.getBoolean("active"), byUser.getOrDefault(id, List.of()));
                })
                .list();
    }

    /**
     * Grants a role. PENDING with a ROLE_GRANT approval when the role carries an approval or money permission,
     * otherwise ACTIVE.
     */
    @Transactional
    public RoleGrantDto grant(NewRoleGrant given) {
        NewRoleGrant request = given.userId() == null ? invite(given) : given;
        UUID tenantId = TenantContext.require();
        UUID granter = currentUser.userId();
        Role role = Role.fromKey(request.role().strip())
                .orElseThrow(() -> new DomainException("unknown_role", "There is no role " + request.role() + ".",
                        HttpStatus.BAD_REQUEST, Map.of("knownRoles", Arrays.stream(Role.values()).map(Role::key)
                        .toList())));
        if (granter.equals(request.userId())) {
            throw segregationOfDuties("no_self_grant", "Nobody can grant a role to themselves. Ask another "
                    + "administrator.");
        }
        List<Map<String, Object>> granteeRows = jdbc.sql("""
                        select display_name, app, active from app_user where tenant_id = :tenantId and id = :id
                        """)
                .param("tenantId", tenantId)
                .param("id", request.userId())
                .query()
                .listOfRows();
        if (granteeRows.isEmpty()) {
            throw DomainException.notFound("User", request.userId());
        }
        Map<String, Object> grantee = granteeRows.getFirst();
        boolean portalRole = !Role.BACKOFFICE.contains(role);
        if (!Boolean.TRUE.equals(grantee.get("active"))
                || !(portalRole ? "portal" : "backoffice").equals(grantee.get("app"))) {
            throw new DomainException("user_cannot_hold_roles", portalRole
                    ? "Portal roles go to active portal users." : "Only active back-office users can hold roles.",
                    HttpStatus.UNPROCESSABLE_CONTENT);
        }
        List<UUID> entityIds = request.entityIds() == null || request.entityIds().isEmpty() ? null
                : request.entityIds().stream().distinct().toList();
        if (entityIds != null) {
            Set<UUID> known = entities.list().stream().map(LegalEntity::id).collect(Collectors.toSet());
            List<UUID> unknown = entityIds.stream().filter(id -> !known.contains(id)).toList();
            if (!unknown.isEmpty()) {
                throw new DomainException("unknown_entity", "The grant names entities that do not exist.",
                        HttpStatus.BAD_REQUEST, Map.of("entityIds", unknown));
            }
        }
        LocalDate validFrom = request.validFrom() == null ? clock.today() : request.validFrom();
        if (request.validTo() != null && request.validTo().isBefore(validFrom)) {
            throw new DomainException("invalid_validity", "The grant must end on or after its first day.",
                    HttpStatus.BAD_REQUEST);
        }
        if (request.delegateOfUserId() != null && (request.validTo() == null
                || request.validTo().isAfter(validFrom.plusDays(31)) || request.delegateOfUserId().equals(request.userId()))) {
            throw new DomainException("invalid_delegation", "A delegation names another user and ends within 31 days.",
                    HttpStatus.UNPROCESSABLE_CONTENT);
        }
        boolean needsApproval = role.permissions().stream().anyMatch(p -> p.isApproval() || p.isMoney());
        UUID grantId = Ids.newId();
        jdbc.sql("""
                        insert into role_grant (id, tenant_id, user_id, role, entity_ids, valid_from, valid_to,
                                                amount_cap_minor, granted_by, state, delegate_of_user_id, note)
                        values (:id, :tenantId, :userId, :role, :entityIds, :validFrom, :validTo, :cap, :grantedBy,
                                :state, :delegateOf, :note)
                        """)
                .param("id", grantId)
                .param("tenantId", tenantId)
                .param("userId", request.userId())
                .param("role", role.key())
                .param("entityIds", entityIds == null ? null : entityIds.toArray(UUID[]::new))
                .param("validFrom", Date.valueOf(validFrom))
                .param("validTo", request.validTo() == null ? null : Date.valueOf(request.validTo()))
                .param("cap", request.amountCapMinor())
                .param("grantedBy", granter)
                .param("state", needsApproval ? "PENDING" : "ACTIVE")
                .param("delegateOf", request.delegateOfUserId())
                .param("note", request.note())
                .update();
        String name = (String) grantee.get("display_name");
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("userId", request.userId().toString());
        data.put("role", role.key());
        data.put("entityIds", entityIds == null ? null : entityIds.stream().map(UUID::toString).toList());
        data.put("validFrom", validFrom.toString());
        data.put("validTo", request.validTo() == null ? null : request.validTo().toString());
        data.put("amountCapMinor", request.amountCapMinor());
        if (request.delegateOfUserId() != null) {
            data.put("delegateOfUserId", request.delegateOfUserId().toString());
            data.put("note", request.note());
        }
        if (needsApproval) {
            LegalEntity entity = entityIds == null ? entities.primary()
                    : entities.find(entityIds.getFirst()).orElseGet(entities::primary);
            ObjectNode payload = json.createObjectNode();
            payload.put("grantId", grantId.toString());
            payload.put("userId", request.userId().toString());
            payload.put("userName", name);
            payload.put("role", role.key());
            payload.set("permissions", json.valueToTree(wires(role)));
            payload.set("entityIds", json.valueToTree(entityIds));
            payload.put("validFrom", validFrom.toString());
            payload.put("validTo", request.validTo() == null ? null : request.validTo().toString());
            if (request.amountCapMinor() != null) {
                payload.put("amountCapMinor", request.amountCapMinor());
            }
            Money cap = request.amountCapMinor() == null ? null
                    : new Money(request.amountCapMinor(), entity.functionalCurrency());
            ApprovalRef approval = approvals.openForReview(new OpenApproval(entity.id(),
                    ApprovalSubjectTypes.ROLE_GRANT, grantId, granter, cap,
                    "Grant the " + role.key() + " role to " + name, payload));
            jdbc.sql("update role_grant set approval_request_id = :requestId where tenant_id = :tenantId and id = :id")
                    .param("requestId", approval.requestId())
                    .param("tenantId", tenantId)
                    .param("id", grantId)
                    .update();
            data.put("approvalRequestId", approval.requestId().toString());
            audit.record("grant.requested", "role_grant", grantId.toString(),
                    "Requested the " + role.key() + " role for " + name + " (waits for the owner's approval)", data);
        } else {
            versions.revoke(request.userId());
            audit.record("grant.created", "role_grant", grantId.toString(),
                    "Granted the " + role.key() + " role to " + name, data);
        }
        return find(grantId).orElseThrow();
    }

    /**
     * r2a 6.3: in prod auth mode a grant without {@code userId} invites {@code email}: a new {@code app_user} with a
     * one-time token (SHA-256 stored, 72 hours) mailed through the outbox; the grant then follows R1's rules.
     */
    private NewRoleGrant invite(NewRoleGrant request) {
        if (authProperties.demo()) {
            throw new DomainException("invitations_prod_only", "Invitations exist only in prod auth mode; the demo "
                    + "uses personas.", HttpStatus.UNPROCESSABLE_CONTENT);
        }
        if (request.email() == null || !request.email().strip().matches("^[^@\\s]+@[^@\\s]+$")
                || request.displayName() == null || request.displayName().isBlank()) {
            throw DomainException.badRequest("validation_failed", "userId, or email and displayName, are required.");
        }
        UUID tenantId = TenantContext.require();
        String app = "portal".equals(request.app()) ? "portal" : "backoffice";
        UUID userId = Ids.newId();
        byte[] raw = new byte[32];
        new java.security.SecureRandom().nextBytes(raw);
        String token = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        byte[] hash;
        try {
            hash = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(token.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        jdbc.sql("""
                        insert into app_user (id, tenant_id, persona_key, display_name, title, email, locale, app,
                                              invite_token_hash, invite_expires_at)
                        values (:id, :t, :persona, :name, '', :email, 'en', :app, :hash, :expires)
                        """)
                .param("id", userId).param("t", tenantId)
                .param("persona", "user-" + userId.toString().substring(0, 8))
                .param("name", request.displayName().strip()).param("email", request.email().strip())
                .param("app", app).param("hash", hash)
                .param("expires", java.sql.Timestamp.from(java.time.Instant.now().plus(java.time.Duration.ofHours(72))))
                .update();
        if (request.partyId() != null) {
            jdbc.sql("update party set user_id = :u, version = version + 1 where tenant_id = :t and id = :p")
                    .param("u", userId).param("t", tenantId).param("p", request.partyId()).update();
        }
        outbox.queueSecretEmail(new app.mizan.platform.outbox.EmailMessage(entities.primary().id(),
                List.of(request.email().strip()), "Your Mizan invitation",
                "You were invited to Mizan. Open /enrol?token=" + Outbox.SECRET
                        + " within 72 hours to set a password and enrol an authenticator app.", null, "app_user",
                userId), token);
        audit.record("user.invited", "app_user", userId.toString(), "Invited " + request.displayName().strip(),
                Map.of("email", request.email().strip(), "app", app));
        return new NewRoleGrant(userId, request.role(), request.entityIds(), request.validFrom(), request.validTo(),
                request.amountCapMinor(), request.delegateOfUserId(), request.note(), null, null, null, null);
    }

    /** Revokes an ACTIVE or PENDING grant (a PENDING one's approval request is cancelled). */
    @Transactional
    public RoleGrantDto revoke(UUID grantId, String reason) {
        UUID tenantId = TenantContext.require();
        RoleGrantDto grant = jdbc.sql("select " + GRANT_COLUMNS + """
                        from role_grant g
                        join app_user gb on gb.id = g.granted_by
                        where g.tenant_id = :tenantId and g.id = :id
                        for update of g
                        """)
                .param("tenantId", tenantId)
                .param("id", grantId)
                .query(this::mapGrant)
                .optional()
                .orElseThrow(() -> DomainException.notFound("Role grant", grantId));
        if ("REVOKED".equals(grant.state())) {
            throw new DomainException("grant_not_active", "The grant is already revoked.", HttpStatus.CONFLICT,
                    Map.of("state", grant.state()));
        }
        if (grant.userId().equals(currentUser.userId())) {
            throw segregationOfDuties("no_self_revoke", "Nobody can revoke their own grant. Ask another "
                    + "administrator.");
        }
        if ("PENDING".equals(grant.state()) && grant.approvalRequestId() != null) {
            approvals.findPending(ApprovalSubjectTypes.ROLE_GRANT, grantId)
                    .ifPresent(pending -> approvals.cancel(pending.id(), "The grant was revoked"));
        }
        setState(grantId, "REVOKED");
        versions.revoke(grant.userId());
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("userId", grant.userId().toString());
        data.put("role", grant.role());
        data.put("previousState", grant.state());
        data.put("reason", reason == null || reason.isBlank() ? null : reason.strip());
        audit.record("grant.revoked", "role_grant", grantId.toString(),
                "Revoked the " + grant.role() + " role of " + userName(grant.userId()), data);
        return find(grantId).orElseThrow();
    }

    Optional<RoleGrantDto> find(UUID grantId) {
        return jdbc.sql("select " + GRANT_COLUMNS + """
                        from role_grant g
                        join app_user gb on gb.id = g.granted_by
                        where g.tenant_id = :tenantId and g.id = :id
                        """)
                .param("tenantId", TenantContext.require())
                .param("id", grantId)
                .query(this::mapGrant)
                .optional();
    }

    /** Moves a grant to {@code state}; true when it was not there already. */
    boolean setState(UUID grantId, String state) {
        return jdbc.sql("""
                        update role_grant set state = :state
                        where tenant_id = :tenantId and id = :id and state <> :state
                        """)
                .param("state", state)
                .param("tenantId", TenantContext.require())
                .param("id", grantId)
                .update() == 1;
    }

    String userName(UUID userId) {
        return jdbc.sql("select display_name from app_user where tenant_id = :tenantId and id = :id")
                .param("tenantId", TenantContext.require())
                .param("id", userId)
                .query(String.class)
                .optional()
                .orElse(userId.toString());
    }

    static DomainException segregationOfDuties(String rule, String message) {
        return new DomainException(SOD_TYPE, "segregation_of_duties", message, HttpStatus.CONFLICT,
                Map.of("rule", rule));
    }

    private static List<String> wires(Role role) {
        return role.permissions().stream().map(Permission::wire).sorted().toList();
    }

    private RoleGrantDto mapGrant(ResultSet rs, int n) throws SQLException {
        Role role = Role.fromKey(rs.getString("role")).orElse(null);
        Array entityArray = rs.getArray("entity_ids");
        List<UUID> entityIds = null;
        if (entityArray != null) {
            entityIds = new ArrayList<>();
            for (Object id : (Object[]) entityArray.getArray()) {
                entityIds.add(id instanceof UUID uuid ? uuid : UUID.fromString(id.toString()));
            }
        }
        long cap = rs.getLong("amount_cap_minor");
        Long amountCap = rs.wasNull() ? null : cap;
        return new RoleGrantDto(rs.getObject("id", UUID.class), rs.getObject("user_id", UUID.class),
                rs.getString("role"), role == null ? List.of() : wires(role), entityIds,
                rs.getObject("valid_from", LocalDate.class), rs.getObject("valid_to", LocalDate.class), amountCap,
                rs.getObject("granted_by", UUID.class), rs.getString("granted_by_name"), rs.getString("state"),
                rs.getObject("approval_request_id", UUID.class),
                rs.getObject("created_at", OffsetDateTime.class).toInstant());
    }
}
