package app.mizan.settlement;

import java.time.LocalDate;
import java.util.Objects;
import java.util.UUID;

/**
 * Command to create the next version of a provider's contract for a legal entity.
 *
 * @param entityId              legal entity that holds the contract (must be in the caller's entity scope)
 * @param providerPartyId       the provider (a party of kind PROVIDER)
 * @param kind                  provider kind; equal to the previous version's
 * @param effectiveFrom         first date of the version: any date for version 1; later versions start no earlier
 *                              than the business date and the previous version's start (never retroactive)
 * @param calendarId            business calendar of the contract; null = the entity's calendar
 * @param terms                 SPEC 5.5a terms including {@code rateCard}
 * @param expectedLatestVersion optimistic concurrency: the caller's view of the latest version, 0 when the provider
 *                              has none yet (the HTTP If-Match value); a mismatch answers 412 {@code stale_version}
 * @param reason                why the version is created (audited)
 */
public record NewContractVersion(
        UUID entityId,
        UUID providerPartyId,
        ProviderKind kind,
        LocalDate effectiveFrom,
        UUID calendarId,
        ContractTerms terms,
        int expectedLatestVersion,
        String reason) {

    public NewContractVersion {
        Objects.requireNonNull(entityId, "entityId");
        Objects.requireNonNull(providerPartyId, "providerPartyId");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(effectiveFrom, "effectiveFrom");
        Objects.requireNonNull(terms, "terms");
        if (expectedLatestVersion < 0) {
            throw new IllegalArgumentException("expectedLatestVersion must be >= 0: " + expectedLatestVersion);
        }
    }
}
