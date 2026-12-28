package app.mizan.settlement.web;

import static org.assertj.core.api.Assertions.assertThat;

import app.mizan.platform.security.Permission;
import org.junit.jupiter.api.Test;

/** The annotation constants name the settlement permissions of SPEC 3.4 exactly. */
class SettlementPermissionsTest {

    @Test
    void everyConstantNamesASettlementPermission() {
        assertThat(Permission.fromWire(SettlementPermissions.SETTLEMENT_READ)).contains(Permission.SETTLEMENT_READ);
        assertThat(Permission.fromWire(SettlementPermissions.CONTRACTS_MANAGE)).contains(Permission.CONTRACTS_MANAGE);
        assertThat(Permission.fromWire(SettlementPermissions.STATEMENTS_DECIDE_FOOTING))
                .contains(Permission.STATEMENTS_DECIDE_FOOTING);
        assertThat(Permission.STATEMENTS_DECIDE_FOOTING.isApproval()).isTrue();
        assertThat(Permission.SETTLEMENT_READ.module()).isEqualTo("settlement");
        assertThat(Permission.CONTRACTS_MANAGE.module()).isEqualTo("settlement");
    }

    @Test
    void theAnnotationExpressionsUseTheConstants() {
        assertThat(SettlementPermissions.HAS_SETTLEMENT_READ).isEqualTo("hasAuthority('settlement:read')");
        assertThat(SettlementPermissions.HAS_CONTRACTS_MANAGE).isEqualTo("hasAuthority('contracts:manage')");
        assertThat(SettlementPermissions.HAS_STATEMENTS_DECIDE_FOOTING)
                .isEqualTo("hasAuthority('statements:decide-footing')");
    }
}
