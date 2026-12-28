package app.mizan.platform.security;

import static app.mizan.platform.tenancy.TestTenants.SEED_TENANT;
import static app.mizan.platform.tenancy.TestTenants.asSystem;
import static app.mizan.platform.tenancy.TestTenants.inTenant;
import static org.assertj.core.api.Assertions.assertThat;

import app.mizan.platform.PlatformServicesTest;
import app.mizan.platform.TestSandbox;
import app.mizan.platform.ids.Ids;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Each tenant's system account, the maker of approval requests that rules and detectors open. */
@PlatformServicesTest
class SystemUsersIT {

    /** Seed user 10, the platform system account (V2 seed). */
    static final UUID SEED_SYSTEM_USER = UUID.fromString("00000000-0000-0000-0002-000000000010");

    @Autowired
    SystemUsers systemUsers;

    @Autowired
    MockMvc mvc;

    @Autowired
    PlatformTransactionManager transactionManager;

    @Test
    void theSeedTenantAndEverySandboxHaveTheirOwnSystemUser() {
        TransactionTemplate transactions = new TransactionTemplate(transactionManager);
        UUID seedSystem = asSystem(transactions, SEED_TENANT, status -> systemUsers.id());
        assertThat(seedSystem).isEqualTo(SEED_SYSTEM_USER);

        TestSandbox sandbox = TestSandbox.create(mvc);
        UUID sandboxSystem = inTenant(transactions, sandbox.tenantId(), status -> systemUsers.id());
        assertThat(sandboxSystem).isEqualTo(Ids.remap(SEED_SYSTEM_USER, sandbox.tenantId())).isNotEqualTo(SEED_SYSTEM_USER);
    }
}
