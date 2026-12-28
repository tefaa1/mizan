package app.mizan.platform.security;

import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Every permission of Mizan (SPEC 3.4). The wire form {@code module:action} travels in the session token
 * ({@code perms} claim) and becomes a Spring Security authority without prefix, so endpoints check
 * {@code @PreAuthorize("hasAuthority('ledger:read')")} (the {@code Permissions} constants hold the same strings for
 * annotations). Approval permissions ({@link #isApproval()}) decide approval requests; segregation of duties is checked
 * on top of them per document, and the admin role never holds one.
 */
public enum Permission {

    LEDGER_READ("ledger:read", "ledger", false),
    COMMERCE_READ("commerce:read", "commerce", false),
    INTAKE_READ("intake:read", "intake", false),
    SETTLEMENT_READ("settlement:read", "settlement", false),
    BANKING_READ("banking:read", "banking", false),
    DISPUTES_READ("disputes:read", "disputes", false),
    REPORTS_READ("reports:read", "reporting", false),
    APPROVALS_READ("approvals:read", "platform", false),
    RULES_READ("rules:read", "postingrules", false),
    AUDIT_READ("audit:read", "platform", false),

    GOLIVE_PREPARE("golive:prepare", "ledger", false),
    GOLIVE_APPROVE("golive:approve", "ledger", true),

    INTAKE_UPLOAD("intake:upload", "intake", false),
    TEMPLATES_AUTHOR("templates:author", "intake", false),
    TEMPLATES_ACTIVATE("templates:activate", "intake", false),
    INTAKE_SPOTCHECK("intake:spotcheck", "intake", true),
    STATEMENTS_APPROVE_REVISION("statements:approve-revision", "intake", true),

    STATEMENTS_DECIDE_FOOTING("statements:decide-footing", "settlement", true),
    CONTRACTS_MANAGE("contracts:manage", "settlement", false),

    BANKRULES_MANAGE("bankrules:manage", "banking", false),
    MONEYACCOUNTS_MANAGE("moneyaccounts:manage", "banking", false),
    MATCHES_PROPOSE("matches:propose", "banking", false),
    MATCHES_APPROVE("matches:approve", "banking", true),

    CLAIMS_MANAGE("claims:manage", "disputes", false),
    WRITEOFFS_REQUEST("writeoffs:request", "disputes", false),
    WRITEOFFS_APPROVE("writeoffs:approve", "disputes", true),
    CLAIMS_ACCEPT_REJECTION("claims:accept-rejection", "disputes", true),

    APPROVALS_FINAL("approvals:final", "platform", true),
    GRANTS_APPROVE("grants:approve", "platform", true),

    EXPORTS_RUN("exports:run", "reporting", false),

    ADMIN_USERS("admin:users", "platform", false),
    ADMIN_SETTINGS("admin:settings", "platform", false),
    ADMIN_CONNECTORS("admin:connectors", "platform", false),

    DEMO_RESET("demo:reset", "platform", false),
    DEMO_CLOCK("demo:clock", "platform", false),

    // R2a (docs/spec/r2-integration.md 6.1)
    PAYABLES_READ("payables:read", "payables", false),
    TAX_READ("tax:read", "tax", false),
    TAX_PREPARE("tax:prepare", "tax", false),
    VENDORS_MANAGE("vendors:manage", "platform", false),
    BANKACCOUNTS_VERIFY("bankaccounts:verify", "platform", false),
    BANKACCOUNTS_APPROVE("bankaccounts:approve", "platform", true),
    BILLS_MANAGE("bills:manage", "payables", false),
    RUNS_PREPARE("runs:prepare", "payables", false),
    BANKLINES_CODE("banklines:code", "banking", false),
    REFUNDS_REQUEST("refunds:request", "commerce", false),
    BILLS_APPROVE("bills:approve", "payables", true),
    SPEND_APPROVE("spend:approve", "payables", true),
    RUNS_APPROVE("runs:approve", "payables", true),
    CASHVARIANCE_APPROVE("cashvariance:approve", "banking", true),
    REFUNDS_APPROVE("refunds:approve", "commerce", true),
    PAYMENTS_RELEASE("payments:release", "payables", false),
    PAYMENTS_MANAGE("payments:manage", "payables", false),
    CASH_MANAGE("cash:manage", "banking", false),
    REFUNDS_PAY("refunds:pay", "payables", false),
    PORTAL_SPEND("portal:spend", "portal", false),
    PORTAL_SUPPLIER("portal:supplier", "portal", false),

    // R2b
    TAX_LOCK("tax:lock", "tax", false),
    CLOSE_READ("close:read", "close", false),
    CLOSE_PREPARE("close:prepare", "close", false),
    CLOSE_CLOSE("close:close", "close", false),
    PERIODS_REOPEN("periods:reopen", "close", false),
    RULES_AUTHOR("rules:author", "postingrules", false),
    JOURNALS_CREATE("journals:create", "ledger", false),
    JOURNALS_APPROVE("journals:approve", "ledger", true),

    // R2c
    TREASURY_READ("treasury:read", "treasury", false),
    PROFITABILITY_READ("profitability:read", "profitability", false),

    // R3
    AI_READ("ai:read", "ai", false);

    /** The application modules a permission can belong to (SPEC 1.1). */
    public static final Set<String> MODULES = Set.of("platform", "ledger", "postingrules", "tax", "commerce", "intake",
            "settlement", "banking", "disputes", "reporting", "payables", "portal", "close", "treasury", "profitability", "ai");

    /** The permissions of release 1 (SPEC 3.4). */
    public static final Set<Permission> R1 = Collections.unmodifiableSet(EnumSet.range(LEDGER_READ, DEMO_CLOCK));

    /** The permissions release 2 adds (R2a, R2b, R2c; docs/spec/r2-integration.md 6.1). */
    public static final Set<Permission> R2 = Collections.unmodifiableSet(EnumSet.range(PAYABLES_READ,
            PROFITABILITY_READ));

    /** The permissions release 3 adds. */
    public static final Set<Permission> R3 = Collections.unmodifiableSet(EnumSet.of(AI_READ));

    private static final Map<String, Permission> BY_WIRE = Arrays.stream(values())
            .collect(Collectors.toUnmodifiableMap(Permission::wire, Function.identity()));

    private final String wire;
    private final String module;
    private final boolean approval;

    Permission(String wire, String module, boolean approval) {
        this.wire = wire;
        this.module = module;
        this.approval = approval;
    }

    /** {@code module:action}, e.g. {@code ledger:read}: the authority string and the {@code perms} claim value. */
    public String wire() {
        return wire;
    }

    /** The application module that owns the permission's endpoints. */
    public String module() {
        return module;
    }

    /** True for permissions that decide approval requests (marked * in SPEC 3.4). */
    public boolean isApproval() {
        return approval;
    }

    /**
     * True for permissions that decide where money goes (PRODUCT 6, JHM-6): in R1 managing money accounts (bank,
     * wallet and cash-box details); R2a adds releasing payment runs, cash and refund payments. A role grant that carries a money or an approval permission waits for the owner's
     * approval ({@code ROLE_GRANT}).
     */
    public boolean isMoney() {
        return this == MONEYACCOUNTS_MANAGE || this == PAYMENTS_RELEASE || this == CASH_MANAGE || this == REFUNDS_PAY;
    }

    /** The permission with this wire form. */
    public static Optional<Permission> fromWire(String wire) {
        return Optional.ofNullable(wire == null ? null : BY_WIRE.get(wire));
    }

    @Override
    public String toString() {
        return wire;
    }
}
