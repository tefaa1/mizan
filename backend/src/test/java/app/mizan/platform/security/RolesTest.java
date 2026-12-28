package app.mizan.platform.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/** Roles and permissions exactly as the table of SPEC 3.4. */
class RolesTest {

    /** Column order of the SPEC table. */
    static final List<Role> COLUMNS = List.of(Role.OWNER, Role.FINANCE_MANAGER, Role.ACCOUNTANT, Role.ANALYST,
            Role.TREASURER, Role.AUDITOR, Role.ADMIN, Role.EMPLOYEE, Role.SUPPLIER);

    /**
     * SPEC 3.4, row by row: the permissions of the row ({@code *} = approval permission) and one mark per column
     * ({@code x} = granted).
     */
    static final Map<String, String> SPEC_TABLE = new LinkedHashMap<>();

    static {
        SPEC_TABLE.put("ledger:read commerce:read intake:read settlement:read banking:read disputes:read reports:read "
                + "approvals:read rules:read", "xxxxxx...");
        SPEC_TABLE.put("audit:read", "xxx..xx..");
        SPEC_TABLE.put("golive:prepare", "..x......");
        SPEC_TABLE.put("golive:approve*", ".x.......");
        SPEC_TABLE.put("intake:upload", ".xxx.....");
        SPEC_TABLE.put("templates:author", ".x.x.....");
        SPEC_TABLE.put("templates:activate intake:spotcheck*", ".x.x.....");
        SPEC_TABLE.put("statements:approve-revision* statements:decide-footing*", ".x.......");
        SPEC_TABLE.put("contracts:manage bankrules:manage", ".x.......");
        SPEC_TABLE.put("moneyaccounts:manage", ".x..x....");
        SPEC_TABLE.put("matches:propose", ".xxx.....");
        SPEC_TABLE.put("matches:approve*", ".x.x.....");
        SPEC_TABLE.put("claims:manage writeoffs:request", ".x.x.....");
        SPEC_TABLE.put("writeoffs:approve* claims:accept-rejection*", ".x.......");
        SPEC_TABLE.put("approvals:final*", "x........");
        SPEC_TABLE.put("grants:approve*", "x........");
        SPEC_TABLE.put("exports:run", ".xx..x...");
        SPEC_TABLE.put("admin:users admin:settings admin:connectors", "......x..");
        SPEC_TABLE.put("demo:reset", "xxxxxxx..");
        SPEC_TABLE.put("demo:clock", "......x..");
        // R2 (docs/spec/r2-integration.md 6.1)
        SPEC_TABLE.put("payables:read tax:read close:read treasury:read", "xxxxxx...");
        SPEC_TABLE.put("tax:prepare vendors:manage bankaccounts:verify bills:manage runs:prepare banklines:code "
                + "refunds:request close:prepare journals:create", ".xx......");
        SPEC_TABLE.put("tax:lock close:close periods:reopen rules:author", ".x.......");
        SPEC_TABLE.put("bankaccounts:approve*", "x........");
        SPEC_TABLE.put("bills:approve* spend:approve* runs:approve* cashvariance:approve* refunds:approve* "
                + "journals:approve*", ".x.......");
        SPEC_TABLE.put("payments:release", ".x..x....");
        SPEC_TABLE.put("payments:manage", ".xx.x....");
        SPEC_TABLE.put("cash:manage refunds:pay", "....x....");
        SPEC_TABLE.put("portal:spend", ".......x.");
        SPEC_TABLE.put("portal:supplier", "........x");
        SPEC_TABLE.put("profitability:read", "xxxx.x...");
        // R3
        SPEC_TABLE.put("ai:read", "xxxxxxx..");
    }

    @Test
    void everyRoleHoldsExactlyThePermissionsOfTheSpecTable() {
        for (int column = 0; column < COLUMNS.size(); column++) {
            Role role = COLUMNS.get(column);
            Set<String> expected = new TreeSet<>();
            for (Map.Entry<String, String> row : SPEC_TABLE.entrySet()) {
                if (row.getValue().charAt(column) == 'x') {
                    expected.addAll(wires(row.getKey()));
                }
            }

            assertThat(role.permissions()).extracting(Permission::wire).as(role.key())
                    .containsExactlyInAnyOrderElementsOf(expected);
        }
    }

    @Test
    void theTableNamesEveryPermissionOnceAndStarsTheApprovalOnes() {
        List<String> listed = new ArrayList<>();
        Set<String> starred = new TreeSet<>();
        for (String row : SPEC_TABLE.keySet()) {
            listed.addAll(wires(row));
            Arrays.stream(row.split(" ")).filter(p -> p.endsWith("*")).map(p -> p.substring(0, p.length() - 1))
                    .forEach(starred::add);
        }

        assertThat(listed).doesNotHaveDuplicates()
                .containsExactlyInAnyOrderElementsOf(Arrays.stream(Permission.values()).map(Permission::wire).toList());
        assertThat(Arrays.stream(Permission.values()).filter(Permission::isApproval).map(Permission::wire))
                .containsExactlyInAnyOrderElementsOf(starred);
        java.util.Set<Permission> all = java.util.EnumSet.copyOf(Permission.R1);
        all.addAll(Permission.R2);
        all.addAll(Permission.R3);
        assertThat(all).containsExactlyInAnyOrder(Permission.values());
        assertThat(Permission.R1).doesNotContainAnyElementsOf(Permission.R2);
    }

    @Test
    void theAdminRoleHoldsNoApprovalPermission() {
        assertThat(Role.ADMIN.permissions()).noneMatch(Permission::isApproval);
        assertThat(Role.ADMIN.permissions()).contains(Permission.DEMO_CLOCK, Permission.ADMIN_SETTINGS);
        assertThat(Arrays.stream(Role.values()).filter(role -> role.permissions().contains(Permission.DEMO_CLOCK)))
                .containsExactly(Role.ADMIN);
    }

    @Test
    void everyPermissionHasAModuleAndAWireForm() {
        for (Permission permission : Permission.values()) {
            assertThat(Permission.MODULES).as(permission.name()).contains(permission.module());
            assertThat(permission.wire()).matches("[a-z]+:[a-z]+(-[a-z]+)*");
            assertThat(permission.name()).isEqualTo(permission.wire().replace(':', '_').replace('-', '_')
                    .toUpperCase(java.util.Locale.ROOT));
            assertThat(Permission.fromWire(permission.wire())).contains(permission);
            assertThat(permission).hasToString(permission.wire());
        }
        assertThat(Permission.fromWire("platform:admin")).isEmpty();
        assertThat(Permission.fromWire("LEDGER:READ")).isEmpty();
        assertThat(Permission.fromWire(null)).isEmpty();
    }

    @Test
    void thePermissionsConstantsAreWireFormsOfTheEnum() throws IllegalAccessException {
        int constants = 0;
        for (Field field : Permissions.class.getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers()) && field.getType() == String.class) {
                String wire = (String) field.get(null);
                assertThat(Permission.fromWire(wire)).as(field.getName()).isPresent();
                assertThat(Permission.valueOf(field.getName()).wire()).isEqualTo(wire);
                constants++;
            }
        }
        assertThat(constants).isPositive();
    }

    @Test
    void roleKeysAreLowerCaseAndRoundTrip() {
        assertThat(Arrays.stream(Role.values()).map(Role::key)).containsExactly("owner", "finance_manager",
                "accountant", "analyst", "treasurer", "auditor", "admin", "employee", "supplier");
        for (Role role : Role.values()) {
            assertThat(Role.fromKey(role.key())).contains(role);
        }
        assertThat(Role.fromKey("ADMIN")).isEmpty();
        assertThat(Role.fromKey("employee")).contains(Role.EMPLOYEE);
        assertThat(Role.BACKOFFICE).doesNotContain(Role.EMPLOYEE, Role.SUPPLIER).hasSize(7);
        assertThat(Role.fromKey(null)).isEmpty();
    }

    @Test
    void permissionsOfRolesIsTheSortedUnionOfWires() {
        Set<String> wires = Role.permissionsOf(List.of(Role.TREASURER, Role.AUDITOR));

        assertThat(wires).containsExactly("ai:read", "approvals:read", "audit:read", "banking:read", "cash:manage",
                "close:read", "commerce:read", "demo:reset", "disputes:read", "exports:run", "intake:read",
                "ledger:read", "moneyaccounts:manage", "payables:read", "payments:manage", "payments:release",
                "profitability:read", "refunds:pay", "reports:read", "rules:read", "settlement:read", "tax:read",
                "treasury:read");
        assertThat(Role.permissionsOf(List.of())).isEmpty();
        assertThatThrownBy(() -> wires.add("admin:users")).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> Role.OWNER.permissions().add(Permission.ADMIN_USERS))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    private static List<String> wires(String row) {
        return Arrays.stream(row.split(" ")).map(p -> p.endsWith("*") ? p.substring(0, p.length() - 1) : p)
                .collect(Collectors.toList());
    }
}
