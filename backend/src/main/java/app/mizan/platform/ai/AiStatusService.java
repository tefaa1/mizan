package app.mizan.platform.ai;

import app.mizan.platform.security.SessionUser;
import app.mizan.platform.tenancy.EntityScope;
import app.mizan.platform.tenancy.PrincipalKind;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

/** What {@code GET /api/meta/ai} reports: {@code {"mode":"off"}} with the switch off, else the provider's status. */
@Service
public class AiStatusService {

    private final AiProperties properties;
    private final ObjectProvider<AiStatusProvider> providers;

    AiStatusService(AiProperties properties, ObjectProvider<AiStatusProvider> providers) {
        this.properties = properties;
        this.providers = providers;
    }

    /** The current AI status; exactly {@link AiStatus#off()} when the switch is off. */
    public AiStatus status() {
        if (!properties.enabled()) {
            return AiStatus.off();
        }
        AiStatusProvider provider = providers.getIfUnique();
        if (provider == null) {
            // the startup guard makes this unreachable; never report a mode nobody serves
            return AiStatus.off();
        }
        // only a back-office session sees tenant members; portal and anonymous callers get the public body
        AiStatus status = EntityScope.principalKind().filter(kind -> kind == PrincipalKind.STAFF).isPresent()
                && SessionUser.current().isPresent()
                ? provider.status(SessionUser.require().tenantId()) : provider.status();
        return status == null ? AiStatus.off() : status;
    }

    /** True unless the switch is off. */
    public boolean enabled() {
        return properties.enabled();
    }
}
