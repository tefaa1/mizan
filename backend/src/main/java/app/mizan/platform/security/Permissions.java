package app.mizan.platform.security;

/**
 * Wire strings of the {@link Permission}s that platform endpoints check in annotations
 * ({@code @PreAuthorize("hasAuthority('audit:read')")} needs a compile-time constant). The enum is the source of truth;
 * {@code RolesTest} checks that every constant here names a {@link Permission}.
 */
public final class Permissions {

    /** Read the audit trail. */
    public static final String AUDIT_READ = "audit:read";

    /** Read approval requests. */
    public static final String APPROVALS_READ = "approvals:read";

    /** Manage users and role grants. */
    public static final String ADMIN_USERS = "admin:users";

    /** Workspace settings and administration of the caller's own workspace, e.g. its background jobs. */
    public static final String ADMIN_SETTINGS = "admin:settings";

    /** Manage connectors and the webhook inbox. */
    public static final String ADMIN_CONNECTORS = "admin:connectors";

    /** Reset the caller's own demo sandbox. */
    public static final String DEMO_RESET = "demo:reset";

    /** Move the business date of the caller's demo sandbox. */
    public static final String DEMO_CLOCK = "demo:clock";

    /** Manage vendors and employees as payees (R2a). */
    public static final String VENDORS_MANAGE = "vendors:manage";

    /** Verify a payee bank account by call-back (R2a, level 1 of BANK_ACCOUNT). */
    public static final String BANKACCOUNTS_VERIFY = "bankaccounts:verify";

    /** Approve a payee bank account (R2a, owner). */
    public static final String BANKACCOUNTS_APPROVE = "bankaccounts:approve";

    /** Employee self-service in the portal (R2a). */
    public static final String PORTAL_SPEND = "portal:spend";

    /** Supplier self-service in the portal (R2a). */
    public static final String PORTAL_SUPPLIER = "portal:supplier";

    private Permissions() {
    }
}
