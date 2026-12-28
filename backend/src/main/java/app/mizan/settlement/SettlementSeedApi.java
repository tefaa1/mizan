package app.mizan.settlement;

import java.util.List;
import java.util.UUID;

/**
 * Seed hook of the settlement module (docs/spec/settlement.md, "Seed hooks"): installs the generator's provider
 * contracts ({@code src/main/resources/seed/contracts}) through {@link ProviderContracts#createVersion}, so the seed
 * builder never writes settlement tables itself.
 *
 * <p>Call it with the tenant bound and the legal entity in the entity scope (the seed builder runs inside
 * {@code EntityScope.runWithAll}), after the PROVIDER parties of {@code providers.json} exist.
 */
public interface SettlementSeedApi {

    /** Classpath folder of the seed contracts: {@code providers.json} plus one SPEC 5.5a terms file per provider. */
    String SEED_CONTRACTS = "/seed/contracts/";

    /**
     * Installs version 1 of every contract listed in {@code /seed/contracts/providers.json} for the legal entity:
     * couriers first, then aggregators (whose {@code carriers} must already be PROVIDER parties). Each version starts on
     * the file's {@code effectiveFrom} with the entity's calendar and {@code expectedLatestVersion = 0}.
     *
     * <p>Idempotent: a provider that already has a contract version in the entity is left as it is.
     *
     * @return one version per provider, in file order: the installed version 1, or the provider's latest version when
     *         it already had one
     * @throws IllegalStateException when a provider of the file is not a PROVIDER party of the tenant
     */
    List<ContractVersion> installSeedContracts(UUID entityId);
}
