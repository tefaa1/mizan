package app.mizan.disputes.web;

import static org.assertj.core.api.Assertions.assertThat;

import app.mizan.platform.security.Permission;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Every permission string the disputes endpoints check names a platform permission of the disputes module. */
class DisputesPermissionsTest {

    @Test
    void everyConstantIsADisputesPermission() {
        List<String> wires = List.of(DisputesPermissions.DISPUTES_READ, DisputesPermissions.CLAIMS_MANAGE,
                DisputesPermissions.WRITEOFFS_REQUEST, DisputesPermissions.CLAIMS_ACCEPT_REJECTION);

        for (String wire : wires) {
            assertThat(Permission.fromWire(wire)).as(wire).isPresent();
            assertThat(Permission.fromWire(wire).orElseThrow().module()).as(wire).isEqualTo("disputes");
        }
        assertThat(DisputesPermissions.HAS_DISPUTES_READ).isEqualTo("hasAuthority('disputes:read')");
    }
}
