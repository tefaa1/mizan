package app.mizan.settlement;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/**
 * One version of a provider contract, as {@code settlement.v_contract_terms} shows it, with the rate card in
 * {@code terms.rateCard()}.
 *
 * @param contractId      contract version id
 * @param effectiveTo     the day before the next version starts; null while open-ended (before effectiveFrom when
 *                        the version was replaced before it took effect)
 * @param latestVersion   the provider's latest version number: the ETag / If-Match token of the contract resource
 */
public record ContractVersion(
        UUID contractId,
        UUID entityId,
        UUID providerPartyId,
        String providerCode,
        ProviderKind kind,
        int version,
        int latestVersion,
        LocalDate effectiveFrom,
        LocalDate effectiveTo,
        String currency,
        UUID calendarId,
        ContractTerms terms,
        UUID createdBy,
        Instant createdAt) {

    /** True when this version applies on {@code date}. */
    public boolean inForceOn(LocalDate date) {
        return !date.isBefore(effectiveFrom) && (effectiveTo == null || !date.isAfter(effectiveTo));
    }
}
