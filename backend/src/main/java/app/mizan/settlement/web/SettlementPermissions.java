package app.mizan.settlement.web;

/**
 * Wire strings of the settlement permissions (SPEC 3.4) for {@code @PreAuthorize} annotations, which need compile-time
 * constants. The platform's {@code Permission} enum is the source of truth; {@code SettlementPermissionsTest} checks that
 * every constant names a settlement permission of the enum.
 */
public final class SettlementPermissions {

    /** Read providers, contracts and settlement results (every non-admin role). */
    public static final String SETTLEMENT_READ = "settlement:read";

    /** Create provider contract versions (finance manager). */
    public static final String CONTRACTS_MANAGE = "contracts:manage";

    /** Decide on a statement that does not foot (finance manager; an approval permission with segregation of duties). */
    public static final String STATEMENTS_DECIDE_FOOTING = "statements:decide-footing";

    static final String HAS_SETTLEMENT_READ = "hasAuthority('" + SETTLEMENT_READ + "')";
    static final String HAS_CONTRACTS_MANAGE = "hasAuthority('" + CONTRACTS_MANAGE + "')";
    static final String HAS_STATEMENTS_DECIDE_FOOTING = "hasAuthority('" + STATEMENTS_DECIDE_FOOTING + "')";

    private SettlementPermissions() {
    }
}
