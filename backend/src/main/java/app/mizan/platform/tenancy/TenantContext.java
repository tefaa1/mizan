package app.mizan.platform.tenancy;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.slf4j.MDC;

/**
 * The tenant the current execution works for.
 *
 * <p>Backed by a {@link ScopedValue}: a binding is visible to everything called inside {@link #runAs}/{@link #callAs}
 * on the same thread and disappears when that call returns, so a tenant can never leak into the next request served by
 * a pooled (virtual or platform) thread. The binding is set by the security filter for web requests and by the job
 * runner for jobs.
 *
 * <p>Database access relies on it: the tenant-aware transaction manager copies the bound tenant into the Postgres
 * setting {@code app.tenant_id} when a transaction begins, and Row Level Security filters every row by it. Bind the
 * tenant <em>before</em> starting the transaction; re-binding inside a running transaction does not change the tenant of
 * that transaction.
 */
public final class TenantContext {

    /** MDC key carrying the bound tenant id in log lines. */
    public static final String MDC_KEY = "tenant";

    private static final ScopedValue<UUID> CURRENT = ScopedValue.newInstance();

    private TenantContext() {
    }

    /** The tenant bound to the current execution, if any. */
    public static Optional<UUID> current() {
        return CURRENT.isBound() ? Optional.of(CURRENT.get()) : Optional.empty();
    }

    /**
     * The tenant bound to the current execution.
     *
     * @throws TenantNotBoundException (an {@link IllegalStateException}) when no tenant is bound
     */
    public static UUID require() {
        if (!CURRENT.isBound()) {
            throw new TenantNotBoundException();
        }
        return CURRENT.get();
    }

    /** Runs {@code work} with {@code tenantId} bound and returns its result. */
    public static <T> T callAs(UUID tenantId, Callable<T> work) throws Exception {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(work, "work");
        return ScopedValue.where(CURRENT, tenantId).call(() -> {
            String previous = MDC.get(MDC_KEY);
            MDC.put(MDC_KEY, tenantId.toString());
            try {
                return work.call();
            } finally {
                restoreMdc(previous);
            }
        });
    }

    /** Runs {@code work} with {@code tenantId} bound. */
    public static void runAs(UUID tenantId, Runnable work) {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(work, "work");
        ScopedValue.where(CURRENT, tenantId).run(() -> {
            String previous = MDC.get(MDC_KEY);
            MDC.put(MDC_KEY, tenantId.toString());
            try {
                work.run();
            } finally {
                restoreMdc(previous);
            }
        });
    }

    private static void restoreMdc(String previous) {
        if (previous == null) {
            MDC.remove(MDC_KEY);
        } else {
            MDC.put(MDC_KEY, previous);
        }
    }
}
