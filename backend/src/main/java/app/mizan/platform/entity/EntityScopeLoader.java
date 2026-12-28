package app.mizan.platform.entity;

import app.mizan.platform.tenancy.EntityScope;
import app.mizan.platform.tenancy.TenantContext;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Registers the loader behind {@link EntityScope#allOf}: the ids of the tenant's legal entities, read in a read-only
 * transaction of its own with only the tenant bound ({@code legal_entity} is tenant-scoped, not entity-scoped).
 */
@Component
class EntityScopeLoader implements InitializingBean, DisposableBean {

    private final JdbcClient jdbc;
    private final TransactionTemplate newReadOnly;
    private final Function<UUID, List<UUID>> loader = this::load;

    EntityScopeLoader(JdbcClient jdbc, PlatformTransactionManager transactionManager) {
        this.jdbc = jdbc;
        this.newReadOnly = new TransactionTemplate(transactionManager);
        this.newReadOnly.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.newReadOnly.setReadOnly(true);
    }

    @Override
    public void afterPropertiesSet() {
        EntityScope.registerLoader(loader);
    }

    @Override
    public void destroy() {
        EntityScope.unregisterLoader(loader);
    }

    private List<UUID> load(UUID tenantId) {
        AtomicReference<List<UUID>> ids = new AtomicReference<>(List.of());
        TenantContext.runAs(tenantId, () -> ids.set(newReadOnly.execute(status -> jdbc
                .sql("select id from legal_entity where tenant_id = :tenantId order by code")
                .param("tenantId", tenantId)
                .query(UUID.class)
                .list())));
        return ids.get();
    }
}
