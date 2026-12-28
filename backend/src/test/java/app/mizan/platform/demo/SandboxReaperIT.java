package app.mizan.platform.demo;

import static app.mizan.platform.security.DemoBrowser.json;
import static app.mizan.platform.security.DemoBrowser.uuid;
import static app.mizan.platform.tenancy.TestTenants.asSystem;
import static app.mizan.platform.tenancy.TestTenants.sqlState;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import app.mizan.TestcontainersConfiguration;
import app.mizan.platform.TestSandbox;
import app.mizan.platform.documents.DocumentKind;
import app.mizan.platform.documents.DocumentRef;
import app.mizan.platform.documents.Documents;
import app.mizan.platform.documents.NewDocument;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.security.DemoBrowser;
import app.mizan.platform.security.PlatformWebTest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The sandbox purge: idle sandboxes and sandboxes beyond the cap are deleted, the seed and WARM sandboxes never are;
 * document blobs only deleted sandboxes used go after a grace period.
 */
@PlatformWebTest
class SandboxReaperIT {

    @Autowired
    MockMvc mvc;

    @Autowired
    SandboxReaper reaper;

    @Autowired
    SandboxPool pool;

    @Autowired
    Sandboxes sandboxes;

    @Autowired
    Documents documents;

    @Autowired
    PlatformTransactionManager transactionManager;

    private final JdbcClient superuser = TestcontainersConfiguration.ownerJdbc();

    @Test
    void deletesSandboxesIdleForLongerThanTheTtl() {
        UUID idle = newSandbox();
        UUID active = newSandbox();
        lastActive(idle, "now() - interval '25 hours'");

        reaper.deleteIdle(Duration.ofHours(24));

        assertThat(tenantExists(idle)).isFalse();
        assertThat(rowsOf("app_user", idle)).isZero();
        assertThat(tenantExists(active)).isTrue();
        assertThat(tenantExists(DemoSessionIT.SEED)).isTrue();
    }

    @Test
    void capKeepsTheMostRecentlyActiveSandboxesAndTheWarmOnes() {
        UUID oldest = newSandbox();
        UUID recent = newSandbox();
        // the refills the logins asked for are done: no clone runs while we count. First, so the pass's own cap (which
        // spares sandboxes in use) cannot take the sandbox made idle below
        pool.maintain();
        lastActive(oldest, "timestamptz '2000-01-01 00:00:00+00'");
        long warm = count("pool_state = 'WARM'");
        long sandboxes = count("true");

        int deleted = reaper.enforceCap((int) sandboxes - 1);

        assertThat(deleted).isEqualTo(1);
        assertThat(tenantExists(oldest)).isFalse();
        assertThat(tenantExists(recent)).isTrue();
        assertThat(count("pool_state = 'WARM'")).isEqualTo(warm);
        assertThat(tenantExists(DemoSessionIT.SEED)).isTrue();
    }

    /** Fix SEC-8: the cap never deletes a sandbox someone is using, only idle (or retired) ones. */
    @Test
    void theCapSparesSandboxesInUse() {
        UUID inUse = newSandbox();
        UUID idle = newSandbox();
        pool.maintain();
        lastActive(idle, "now() - interval '1 hour'");
        long sandboxes = count("true");

        int deleted = reaper.enforceCap(0, Duration.ofMinutes(15));

        assertThat(deleted).isPositive();
        assertThat(tenantExists(inUse)).as("active a moment ago").isTrue();
        assertThat(tenantExists(idle)).as("idle for an hour, beyond the cap").isFalse();
        assertThat(count("true")).isLessThan(sandboxes);
    }

    @Test
    void warmSandboxesAreNeverPurgedForIdleness() {
        pool.maintain();
        superuser.sql("update tenant set last_active_at = now() - interval '30 days' where pool_state = 'WARM'")
                .update();
        long warm = count("pool_state = 'WARM'");

        reaper.deleteIdle(Duration.ofHours(24));

        assertThat(warm).isPositive();
        assertThat(count("pool_state = 'WARM'")).isEqualTo(warm);
    }


    @Test
    void thePurgeDeletesTheDocumentBlobsOnlyDeletedSandboxesUsedOnceTheGracePeriodIsOver() {
        UUID gone = newSandbox();
        UUID kept = newSandbox();
        byte[] orphan = content("orphan");
        byte[] shared = content("shared");
        byte[] recent = content("recent");
        storeIn(gone, "orphan.csv", orphan);
        storeIn(gone, "shared.csv", shared);
        storeIn(kept, "shared.csv", shared);
        storeIn(gone, "recent.csv", recent);
        sandboxes.delete(gone);
        lastStored(orphan, "now() - interval '2 hours'");
        lastStored(shared, "now() - interval '2 hours'");

        reaper.purge();

        assertThat(blobExists(orphan)).as("unreferenced and past the grace period").isFalse();
        assertThat(blobExists(shared)).as("still referenced by another sandbox").isTrue();
        assertThat(blobExists(recent)).as("unreferenced, but stored within the grace period").isTrue();
        storeIn(kept, "again.csv", shared);
        assertThat(superuser.sql("select created_at > now() - interval '1 minute' from document_blob where sha256 = :sha")
                .param("sha", sha256(shared)).query(Boolean.class).single())
                .as("storing existing content again refreshes the blob").isTrue();
    }

    @Test
    void orphanBlobsAreNeverDeletedWithinTenMinutesOfBeingStored() {
        JdbcClient cloner = TestcontainersConfiguration.clonerJdbc();

        assertThatThrownBy(() -> cloner.sql("select platform_purge_orphan_blobs(interval '9 minutes')")
                .query(Integer.class).single())
                .satisfies(e -> assertThat(sqlState(e)).isEqualTo("22023"));
        Integer purged = cloner.sql("select platform_purge_orphan_blobs(interval '10 minutes')")
                .query(Integer.class).single();
        assertThat(purged).isNotNegative();
    }
    @Test
    void sessionsOfAPurgedSandboxAreRejected() {
        DemoBrowser browser = new DemoBrowser(mvc);
        UUID sandbox = uuid(browser.loginAs("owner"), "$.tenant.id");
        assertThat(browser.get("/api/auth/me").getResponse().getStatus()).isEqualTo(200);
        lastActive(sandbox, "now() - interval '2 days'");

        reaper.deleteIdle(Duration.ofHours(24));
        MvcResult result = browser.get("/api/auth/me");

        assertThat(result.getResponse().getStatus()).isEqualTo(401);
        assertThat((String) json(result, "$.code")).isEqualTo("session_expired");
    }

    private UUID newSandbox() {
        return uuid(new DemoBrowser(mvc).loginAs("owner"), "$.tenant.id");
    }

    private void lastActive(UUID tenantId, String sqlTimestamp) {
        superuser.sql("update tenant set last_active_at = " + sqlTimestamp + " where id = :id")
                .param("id", tenantId).update();
    }

    private long count(String condition) {
        return superuser.sql("select count(*) from tenant where kind = 'SANDBOX' and " + condition)
                .query(Long.class).single();
    }

    private boolean tenantExists(UUID tenantId) {
        return superuser.sql("select count(*) from tenant where id = :id").param("id", tenantId)
                .query(Long.class).single() == 1;
    }

    private long rowsOf(String table, UUID tenantId) {
        return superuser.sql("select count(*) from " + table + " where tenant_id = :tenantId")
                .param("tenantId", tenantId).query(Long.class).single();
    }

    private DocumentRef storeIn(UUID tenantId, String fileName, byte[] content) {
        return asSystem(new TransactionTemplate(transactionManager), tenantId, status -> documents.store(
                new NewDocument(Ids.remap(TestSandbox.SEED_ENTITY, tenantId), DocumentKind.UPLOAD, null, null, null,
                        fileName, "text/csv", null), content));
    }

    private static byte[] content(String label) {
        return (label + "," + UUID.randomUUID() + "\n").getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] sha256(byte[] content) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(content);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private void lastStored(byte[] content, String sqlTimestamp) {
        superuser.sql("update document_blob set created_at = " + sqlTimestamp + " where sha256 = :sha")
                .param("sha", sha256(content)).update();
    }

    private boolean blobExists(byte[] content) {
        return superuser.sql("select count(*) from document_blob where sha256 = :sha").param("sha", sha256(content))
                .query(Long.class).single() == 1;
    }
}
