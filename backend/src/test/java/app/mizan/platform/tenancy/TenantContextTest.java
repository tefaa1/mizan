package app.mizan.platform.tenancy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

class TenantContextTest {

    private static final UUID TENANT_A = UUID.fromString("0190c1f0-0000-7000-8000-00000000000a");
    private static final UUID TENANT_B = UUID.fromString("0190c1f0-0000-7000-8000-00000000000b");

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    void nothingIsBoundByDefault() {
        assertThat(TenantContext.current()).isEmpty();
        assertThatThrownBy(TenantContext::require)
                .isInstanceOf(TenantNotBoundException.class)
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void callAsBindsTheTenantForTheCallOnly() throws Exception {
        UUID seen = TenantContext.callAs(TENANT_A, TenantContext::require);

        assertThat(seen).isEqualTo(TENANT_A);
        assertThat(TenantContext.current()).isEmpty();
    }

    @Test
    void runAsBindsTheTenantForTheCallOnly() {
        AtomicReference<Optional<UUID>> seen = new AtomicReference<>();

        TenantContext.runAs(TENANT_B, () -> seen.set(TenantContext.current()));

        assertThat(seen.get()).contains(TENANT_B);
        assertThat(TenantContext.current()).isEmpty();
    }

    @Test
    void nestedBindingsShadowAndRestore() throws Exception {
        TenantContext.callAs(TENANT_A, () -> {
            TenantContext.runAs(TENANT_B, () -> assertThat(TenantContext.require()).isEqualTo(TENANT_B));
            assertThat(TenantContext.require()).isEqualTo(TENANT_A);
            assertThat(MDC.get(TenantContext.MDC_KEY)).isEqualTo(TENANT_A.toString());
            return null;
        });
        assertThat(MDC.get(TenantContext.MDC_KEY)).isNull();
    }

    @Test
    void theTenantIsInTheMdcDuringTheCall() {
        MDC.put(TenantContext.MDC_KEY, "outer");

        TenantContext.runAs(TENANT_A, () -> assertThat(MDC.get(TenantContext.MDC_KEY)).isEqualTo(TENANT_A.toString()));

        assertThat(MDC.get(TenantContext.MDC_KEY)).isEqualTo("outer");
    }

    @Test
    void checkedExceptionsPropagateAndTheBindingEnds() {
        assertThatThrownBy(() -> TenantContext.callAs(TENANT_A, () -> {
            throw new IOException("boom");
        })).isInstanceOf(IOException.class).hasMessage("boom");

        assertThat(TenantContext.current()).isEmpty();
        assertThat(MDC.get(TenantContext.MDC_KEY)).isNull();
    }

    @Test
    void theBindingDoesNotLeakIntoOtherThreads() throws Exception {
        Optional<UUID> inOtherThread = TenantContext.callAs(TENANT_A,
                () -> CompletableFuture.supplyAsync(TenantContext::current).get());

        assertThat(inOtherThread).isEmpty();
    }

    @Test
    void nullsAreRejected() {
        assertThatThrownBy(() -> TenantContext.callAs(null, () -> 1)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> TenantContext.runAs(TENANT_A, null)).isInstanceOf(NullPointerException.class);
    }
}
