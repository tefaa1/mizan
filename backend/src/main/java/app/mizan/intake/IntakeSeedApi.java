package app.mizan.intake;

import java.util.List;
import java.util.function.Function;

/**
 * Seed hook of intake (docs/spec/intake.md, "Seed hooks"): installs the templates shipped under
 * {@code intake/templates/*.json} as ACTIVE versions of the tenant bound in {@code TenantContext}, each verified on its
 * generator sample. The seed builder calls it once per tenant before it uploads the pre-tour statements through
 * {@link IntakeApi#upload}; the Nile new layout ({@code nile-xlsx-v2}) is never installed, so tour step 6 can map it.
 *
 * <p>Templates are not seeded by a migration: a template's fingerprint is computed from a real file (the generator's
 * sample bytes) and its author is the tenant's system user, neither of which a migration can know.
 */
public interface IntakeSeedApi {

    /** The generator file names whose bytes {@link #installSeedTemplates} reads, in installation order. */
    List<String> seedSampleFiles();

    /**
     * Installs every shipped template with {@code seedInstalls = true} through
     * {@link IntakeApi#installActiveTemplate}: the counterparty is resolved by party code in the tenant, and the sample
     * is parsed and must pass a verifying oracle tier. Idempotent: a layout that already has an ACTIVE template is
     * returned as it is.
     *
     * @param samples the bytes of a generator file by name ({@link #seedSampleFiles()}); null when missing
     * @return the installed (or already ACTIVE) templates, in installation order
     * @throws IllegalArgumentException when a sample is missing or does not verify
     */
    List<IntakeApi.InstalledTemplate> installSeedTemplates(Function<String, byte[]> samples);

    /**
     * Installs the built-in templates of the R2 kinds (CASH_COUNT_CSV, STOCK_SNAPSHOT_CSV_V1, EG_ERECEIPTS_CSV_V1) as
     * ACTIVE templates of the bound tenant, each verified on its bundled sample. Idempotent like
     * {@link #installSeedTemplates}, which also calls it.
     */
    List<IntakeApi.InstalledTemplate> installBuiltInTemplates();
}
