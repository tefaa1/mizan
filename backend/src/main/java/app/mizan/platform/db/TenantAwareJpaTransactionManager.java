package app.mizan.platform.db;

import app.mizan.platform.tenancy.EntityScope;
import app.mizan.platform.tenancy.EntityScope.TransactionSettings;
import app.mizan.platform.tenancy.TenantContext;
import jakarta.persistence.EntityManagerFactory;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.datasource.ConnectionHolder;
import org.springframework.orm.jpa.EntityManagerHolder;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * JPA transaction manager that hands the tenant bound in {@link TenantContext} and the entity scope bound in
 * {@link EntityScope} to Postgres Row Level Security (ADR-013).
 *
 * <p>Right after a transaction begins it runs, in one statement, {@code set_config} for {@code app.tenant_id},
 * {@code app.entity_ids} (a uuid array literal, {@code {}} when no scope is bound), {@code app.principal_kind}
 * ({@code staff}, {@code system}, {@code portal}, or empty when no scope is bound), {@code app.party_id} and
 * {@code app.user_id} (a portal session's party and user, empty for every other principal) on the transaction's
 * connection. The settings are transaction-local, so they are discarded at commit or rollback and never travel with a
 * pooled connection; all five are always written, so nothing of an earlier binding can survive into this transaction.
 * Without a bound tenant nothing is set and the RLS policies match no row: reads return nothing and writes to
 * tenant-scoped tables fail. JPA and {@code JdbcClient}/{@code JdbcTemplate} share the same connection inside the
 * transaction, so both are covered.
 */
public class TenantAwareJpaTransactionManager extends JpaTransactionManager {

    static final String SET_CONTEXT_SQL = "select set_config('app.tenant_id', ?, true),"
            + " set_config('app.entity_ids', ?, true), set_config('app.principal_kind', ?, true),"
            + " set_config('app.party_id', ?, true), set_config('app.user_id', ?, true)";

    private static final Logger log = LoggerFactory.getLogger(TenantAwareJpaTransactionManager.class);

    public TenantAwareJpaTransactionManager(EntityManagerFactory entityManagerFactory) {
        super(entityManagerFactory);
    }

    @Override
    protected void doBegin(Object transaction, TransactionDefinition definition) {
        super.doBegin(transaction, definition);
        Optional<UUID> tenant = TenantContext.current();
        if (tenant.isEmpty()) {
            return;
        }
        try {
            bind(tenant.get().toString(), EntityScope.transactionSettings());
        } catch (RuntimeException | SQLException ex) {
            abortBegin(transaction, ex);
            throw new CannotCreateTransactionException("Could not bind tenant " + tenant.get() + " to the transaction", ex);
        }
    }

    private void bind(String tenantId, TransactionSettings scope) throws SQLException {
        DataSource dataSource = getDataSource();
        ConnectionHolder holder = dataSource == null ? null
                : (ConnectionHolder) TransactionSynchronizationManager.getResource(dataSource);
        if (holder != null) {
            Connection connection = holder.getConnection();
            try (PreparedStatement statement = connection.prepareStatement(SET_CONTEXT_SQL)) {
                statement.setString(1, tenantId);
                statement.setString(2, scope.entityIds());
                statement.setString(3, scope.principalKind());
                statement.setString(4, scope.partyId());
                statement.setString(5, scope.userId());
                statement.execute();
            }
        } else {
            // No JDBC connection exposed for the DataSource (unusual setup): go through the EntityManager instead.
            EntityManagerHolder emHolder =
                    (EntityManagerHolder) TransactionSynchronizationManager.getResource(obtainEntityManagerFactory());
            if (emHolder == null) {
                throw new IllegalStateException("No transactional EntityManager bound after transaction begin");
            }
            emHolder.getEntityManager().createNativeQuery(SET_CONTEXT_SQL)
                    .setParameter(1, tenantId)
                    .setParameter(2, scope.entityIds())
                    .setParameter(3, scope.principalKind())
                    .setParameter(4, scope.partyId())
                    .setParameter(5, scope.userId())
                    .getSingleResult();
        }
        log.trace("Bound tenant {} (entities {}, principal '{}', party '{}', user '{}') to the new transaction",
                tenantId, scope.entityIds(), scope.principalKind(), scope.partyId(), scope.userId());
    }

    /** Rolls back and releases a transaction whose tenant could not be bound, so no half-begun state leaks. */
    private void abortBegin(Object transaction, Exception cause) {
        try {
            EntityManagerHolder emHolder =
                    (EntityManagerHolder) TransactionSynchronizationManager.getResource(obtainEntityManagerFactory());
            if (emHolder != null && emHolder.getEntityManager().getTransaction().isActive()) {
                emHolder.getEntityManager().getTransaction().rollback();
            }
        } catch (RuntimeException rollbackFailure) {
            cause.addSuppressed(rollbackFailure);
        } finally {
            doCleanupAfterCompletion(transaction);
        }
    }
}
