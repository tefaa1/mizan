package app.mizan.platform.tenancy;

/**
 * Thrown by {@link TenantContext#require()} when the current execution has no tenant. In a web request this means the
 * caller has no tenant-scoped session, so the API answers 401.
 */
public class TenantNotBoundException extends IllegalStateException {

    public TenantNotBoundException() {
        super("No tenant is bound to the current execution; wrap the work in TenantContext.runAs/callAs");
    }
}
