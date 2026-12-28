package app.mizan.platform.security;

import static app.mizan.platform.security.Permission.*;

import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/**
 * The back-office roles of release 1 and their fixed permission sets (SPEC 3.4). A user holds roles through
 * {@code role_grant} rows (by {@link #key()}); their permissions are the union of the roles' permissions. The admin
 * role administers users, settings and connectors but never holds an approval permission (checked when the enum loads
 * and by {@code RolesTest}).
 */
public enum Role {

    OWNER(union(reads(), EnumSet.of(AUDIT_READ, APPROVALS_FINAL, GRANTS_APPROVE, DEMO_RESET, BANKACCOUNTS_APPROVE,
            PROFITABILITY_READ))),

    FINANCE_MANAGER(union(reads(), EnumSet.of(AUDIT_READ, GOLIVE_APPROVE, INTAKE_UPLOAD, TEMPLATES_AUTHOR,
            TEMPLATES_ACTIVATE, INTAKE_SPOTCHECK, STATEMENTS_APPROVE_REVISION, STATEMENTS_DECIDE_FOOTING,
            CONTRACTS_MANAGE, BANKRULES_MANAGE, MONEYACCOUNTS_MANAGE, MATCHES_PROPOSE, MATCHES_APPROVE, CLAIMS_MANAGE,
            WRITEOFFS_REQUEST, WRITEOFFS_APPROVE, CLAIMS_ACCEPT_REJECTION, EXPORTS_RUN, DEMO_RESET, TAX_PREPARE,
            TAX_LOCK, VENDORS_MANAGE, BANKACCOUNTS_VERIFY, BILLS_MANAGE, RUNS_PREPARE, BANKLINES_CODE, REFUNDS_REQUEST,
            BILLS_APPROVE, SPEND_APPROVE, RUNS_APPROVE, CASHVARIANCE_APPROVE, REFUNDS_APPROVE, PAYMENTS_RELEASE,
            PAYMENTS_MANAGE, CLOSE_PREPARE, CLOSE_CLOSE, PERIODS_REOPEN, RULES_AUTHOR, JOURNALS_CREATE,
            JOURNALS_APPROVE, PROFITABILITY_READ))),

    ACCOUNTANT(union(reads(), EnumSet.of(AUDIT_READ, GOLIVE_PREPARE, INTAKE_UPLOAD, MATCHES_PROPOSE, EXPORTS_RUN,
            DEMO_RESET, TAX_PREPARE, VENDORS_MANAGE, BANKACCOUNTS_VERIFY, BILLS_MANAGE, RUNS_PREPARE, BANKLINES_CODE,
            REFUNDS_REQUEST, PAYMENTS_MANAGE, CLOSE_PREPARE, JOURNALS_CREATE, PROFITABILITY_READ))),

    ANALYST(union(reads(), EnumSet.of(INTAKE_UPLOAD, TEMPLATES_AUTHOR, TEMPLATES_ACTIVATE, INTAKE_SPOTCHECK,
            MATCHES_PROPOSE, MATCHES_APPROVE, CLAIMS_MANAGE, WRITEOFFS_REQUEST, DEMO_RESET, PROFITABILITY_READ))),

    TREASURER(union(reads(), EnumSet.of(MONEYACCOUNTS_MANAGE, DEMO_RESET, PAYMENTS_RELEASE, PAYMENTS_MANAGE,
            CASH_MANAGE, REFUNDS_PAY))),

    AUDITOR(union(reads(), EnumSet.of(AUDIT_READ, EXPORTS_RUN, DEMO_RESET, PROFITABILITY_READ))),

    ADMIN(EnumSet.of(AI_READ, AUDIT_READ, ADMIN_USERS, ADMIN_SETTINGS, ADMIN_CONNECTORS, DEMO_RESET, DEMO_CLOCK)),

    /** Portal role of an employee (R2a): own claims, advances, payslips; a line manager also decides the team's. */
    EMPLOYEE(EnumSet.of(PORTAL_SPEND)),

    /** Portal role of a supplier (R2a): own bills, payments, statement and bank account. */
    SUPPLIER(EnumSet.of(PORTAL_SUPPLIER));

    /** The back-office roles (R1's seven); the portal roles are {@link #EMPLOYEE} and {@link #SUPPLIER}. */
    public static final Set<Role> BACKOFFICE = Collections.unmodifiableSet(EnumSet.range(OWNER, ADMIN));

    private final Set<Permission> permissions;

    Role(Set<Permission> permissions) {
        this.permissions = Collections.unmodifiableSet(EnumSet.copyOf(permissions));
    }

    static {
        for (Permission permission : ADMIN.permissions) {
            if (permission.isApproval()) {
                throw new ExceptionInInitializerError("The admin role must not hold approval permission " + permission);
            }
        }
    }

    /** The role's key as stored in {@code role_grant.role} and sent in the {@code roles} claim, e.g. {@code finance_manager}. */
    public String key() {
        return name().toLowerCase(Locale.ROOT);
    }

    public Set<Permission> permissions() {
        return permissions;
    }

    /** The role with this key ({@code finance_manager}). */
    public static Optional<Role> fromKey(String key) {
        if (key == null) {
            return Optional.empty();
        }
        return Arrays.stream(values()).filter(role -> role.key().equals(key)).findFirst();
    }

    /** The union of the roles' permissions as sorted wire strings (the {@code perms} claim). */
    public static Set<String> permissionsOf(Collection<Role> roles) {
        Set<String> wires = new TreeSet<>();
        for (Role role : roles) {
            for (Permission permission : role.permissions) {
                wires.add(permission.wire());
            }
        }
        return Collections.unmodifiableSet(wires);
    }

    private static Set<Permission> reads() {
        return EnumSet.of(LEDGER_READ, COMMERCE_READ, INTAKE_READ, SETTLEMENT_READ, BANKING_READ, DISPUTES_READ,
                REPORTS_READ, APPROVALS_READ, RULES_READ, PAYABLES_READ, TAX_READ, CLOSE_READ, TREASURY_READ,
                AI_READ);
    }

    private static Set<Permission> union(Set<Permission> a, Set<Permission> b) {
        EnumSet<Permission> all = EnumSet.noneOf(Permission.class);
        all.addAll(a);
        all.addAll(b);
        return all;
    }
}
