package app.mizan.platform.demo;

import app.mizan.platform.audit.Actor;
import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.demo.DemoDirectory.DemoUser;
import app.mizan.platform.demo.DemoDirectory.TenantRecord;
import app.mizan.platform.events.EventHub;
import app.mizan.platform.security.AuthProperties;
import app.mizan.platform.security.SessionUser;
import app.mizan.platform.security.SessionVersions;
import app.mizan.platform.tenancy.TenantContext;
import app.mizan.platform.web.DomainException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The signed-in session, whatever signed it in: {@code GET /api/auth/me} and {@code POST /api/auth/logout}. Registered
 * in every auth mode (ADR-015); the persona switcher it returns lists the demo personas only while persona logins are on
 * ({@link DemoSessions}), and is empty otherwise.
 *
 * <p>Every database step binds its tenant in {@link TenantContext} <em>before</em> its transaction starts, so the
 * tenant-aware transaction manager hands it to row-level security.
 */
@Service
class UserSessions {

    private final DemoDirectory directory;
    private final SessionVersions versions;
    private final EventHub events;
    private final AuditLog audit;
    private final ObjectProvider<DemoSessions> demoSessions;
    private final boolean personaLogin;
    private final TransactionTemplate writeTx;
    private final TransactionTemplate readTx;

    UserSessions(DemoDirectory directory, SessionVersions versions, EventHub events, AuditLog audit,
            ObjectProvider<DemoSessions> demoSessions, AuthProperties auth, PlatformTransactionManager transactions) {
        this.directory = directory;
        this.versions = versions;
        this.events = events;
        this.audit = audit;
        this.demoSessions = demoSessions;
        this.personaLogin = auth.personaLoginEnabled();
        this.writeTx = new TransactionTemplate(transactions);
        this.readTx = new TransactionTemplate(transactions);
        this.readTx.setReadOnly(true);
    }

    /** The user, workspace, permissions, entity scope and the switchable personas of a session. */
    MeResponse me(SessionUser session) {
        List<PersonaView> personas = switchablePersonas();
        return inTenant(session.tenantId(), () -> readTx.execute(status -> {
            DemoUser user = directory.user(session.tenantId(), session.userId()).orElseThrow(UserSessions::sessionGone);
            TenantRecord tenant = directory.tenant(session.tenantId()).orElseThrow(UserSessions::sessionGone);
            return SessionIssuer.withAuthenticator(
                    meResponse(session, user, personas, tenant, directory.entities(session.tenantId())), user.persona(),
                    personaLogin);
        }));
    }

    /** Signs the user out everywhere: their sessions are revoked and their event streams end (after commit). */
    void logout(SessionUser session) {
        inTenant(session.tenantId(), () -> writeTx.execute(status -> {
            String name = directory.user(session.tenantId(), session.userId())
                    .map(DemoUser::displayName)
                    .orElse(session.persona());
            versions.revoke(session.userId());
            events.closeUser(session.tenantId(), session.userId());
            audit.record(Actor.human(session.userId()), "auth.logout", "app_user", session.userId().toString(),
                    name + " signed out", Map.of("persona", session.persona()));
            return null;
        }));
    }

    /** The persona switcher: the seed's personas while persona logins exist, else nobody. */
    private List<PersonaView> switchablePersonas() {
        if (!personaLogin) {
            return List.of();
        }
        DemoSessions demo = demoSessions.getIfAvailable();
        return demo == null ? List.of() : demo.personas();
    }

    /** The body of {@code GET /api/auth/me} (and of a sign-in): the entities are those of the session's scope. */
    static MeResponse meResponse(SessionUser session, DemoUser user, List<PersonaView> personas, TenantRecord tenant,
            List<MeResponse.EntityInfo> entities) {
        return new MeResponse(
                new MeResponse.UserInfo(user.id(), user.displayName(), user.title(), user.persona(), user.app(),
                        user.locale()),
                new MeResponse.TenantInfo(tenant.id(), tenant.name(), tenant.kind(), tenant.createdAt(),
                        tenant.asOfDate(), tenant.primaryEntityId()),
                session.roles(),
                session.permissions(),
                entities.stream().filter(entity -> session.entityIds().contains(entity.id())).toList(),
                personas);
    }

    static DomainException sessionGone() {
        return new DomainException("session_expired", "Your session is no longer valid. Sign in again.",
                HttpStatus.UNAUTHORIZED);
    }

    /** Runs {@code work} with {@code tenantId} bound; transactions started inside it are scoped to that tenant. */
    static <T> T inTenant(UUID tenantId, Supplier<T> work) {
        try {
            return TenantContext.callAs(tenantId, work::get);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
