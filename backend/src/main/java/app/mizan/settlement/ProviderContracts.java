package app.mizan.settlement;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Provider contracts of the caller's tenant (SPEC 5.5): effective-dated, append-only versions. Used by the contract
 * endpoints and by the seed builder, which creates every seed contract through it (SPEC 6.2). Other business modules
 * read contracts through {@code settlement.v_contract_terms} instead (disputes must, SPEC 1.1).
 *
 * <p>Calls run in the caller's transaction, tenant and entity scope; every created version writes the audit event
 * {@code settlement.contract_version_created}.
 */
public interface ProviderContracts {

    /**
     * Creates the next version (latest + 1) of the provider's contract for the entity, with its rate card.
     *
     * @throws app.mizan.platform.web.DomainException 412 {@code stale_version} when
     *         {@link NewContractVersion#expectedLatestVersion()} is not the latest version; 422 {@code contract_invalid}
     *         when the terms break a cross-member rule or the party is not a PROVIDER; 422
     *         {@code contract_retroactive} when a later version starts before the business date or before the
     *         previous version; 409 {@code contract_kind_changed} when the kind or currency differs from the previous
     *         version's
     */
    ContractVersion createVersion(NewContractVersion command);

    /** The version in force on {@code date} (the highest version with effectiveFrom <= date), if any. */
    Optional<ContractVersion> inForce(UUID entityId, UUID providerPartyId, LocalDate date);

    /** Every version of the provider's contract for the entity, oldest first. */
    List<ContractVersion> versions(UUID entityId, UUID providerPartyId);
}
