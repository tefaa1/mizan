package app.mizan.platform.users;

import app.mizan.platform.approvals.ApprovalDecision;
import app.mizan.platform.approvals.ApprovalRequestView;
import app.mizan.platform.approvals.ApprovalSubjectHandler;
import app.mizan.platform.approvals.ApprovalSubjectTypes;
import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.security.Permission;
import app.mizan.platform.security.SessionVersions;
import app.mizan.platform.web.DomainException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Decides PENDING role grants (subject type ROLE_GRANT, {@code grants:approve}): approval activates the grant,
 * rejection revokes it. The grantee can never decide their own grant; the granter is the request's maker, whom the
 * approvals engine already refuses.
 */
@Component
class RoleGrantApprovalHandler implements ApprovalSubjectHandler {

    private final RoleGrantService grants;
    private final SessionVersions versions;
    private final AuditLog audit;

    RoleGrantApprovalHandler(RoleGrantService grants, SessionVersions versions, AuditLog audit) {
        this.grants = grants;
        this.versions = versions;
        this.audit = audit;
    }

    @Override
    public String subjectType() {
        return ApprovalSubjectTypes.ROLE_GRANT;
    }

    @Override
    public Permission defaultPermission() {
        return Permission.GRANTS_APPROVE;
    }

    @Override
    public void beforeDecision(ApprovalRequestView request, UUID deciderId, ApprovalDecision decision) {
        RoleGrantDto grant = grant(request);
        if (grant.userId().equals(deciderId)) {
            throw RoleGrantService.segregationOfDuties("no_self_grant",
                    "Nobody can decide a role grant made out to themselves.");
        }
        if (!"PENDING".equals(grant.state())) {
            throw DomainException.conflict("grant_not_pending", "The grant is no longer pending.");
        }
        boolean money = app.mizan.platform.security.Role.fromKey(grant.role())
                .map(r -> r.permissions().stream().anyMatch(app.mizan.platform.security.Permission::isMoney))
                .orElse(false);
        if (money && decision == ApprovalDecision.APPROVE) {
            app.mizan.platform.security.StepUp.require();
        }
    }

    @Override
    public void onApproved(ApprovalRequestView request, UUID finalApproverId) {
        RoleGrantDto grant = grant(request);
        if (grants.setState(grant.id(), "ACTIVE")) {
            versions.revoke(grant.userId());
            audit.record("grant.activated", "role_grant", grant.id().toString(), "Activated the " + grant.role()
                    + " role of " + grants.userName(grant.userId()) + " after approval", data(request, grant));
        }
    }

    @Override
    public void onRejected(ApprovalRequestView request, UUID deciderId, String reason) {
        RoleGrantDto grant = grant(request);
        if (grants.setState(grant.id(), "REVOKED")) {
            Map<String, Object> data = data(request, grant);
            data.put("reason", reason);
            audit.record("grant.rejected", "role_grant", grant.id().toString(), "The " + grant.role()
                    + " role of " + grants.userName(grant.userId()) + " was rejected", data);
        }
    }

    private RoleGrantDto grant(ApprovalRequestView request) {
        return grants.find(request.subjectId())
                .orElseThrow(() -> DomainException.notFound("Role grant", request.subjectId()));
    }

    private static Map<String, Object> data(ApprovalRequestView request, RoleGrantDto grant) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("approvalRequestId", request.id().toString());
        data.put("userId", grant.userId().toString());
        data.put("role", grant.role());
        return data;
    }
}
