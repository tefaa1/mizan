package app.mizan.settlement.web;

import app.mizan.settlement.ContractTerms;
import app.mizan.settlement.ProviderKind;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * A provider's contract version with its full terms (rate card included). Sent with {@code ETag: "<latestVersion>"},
 * the token {@code PUT /api/providers/{id}/contract} expects in {@code If-Match}.
 *
 * @param version       the version shown (in force on the business date unless another was asked for)
 * @param latestVersion the provider's latest version (may be a future-dated one); the concurrency token
 * @param effectiveTo   day before the next version starts; null while open-ended
 * @param versions      every version, oldest first
 */
public record ProviderContractResponse(
        UUID contractId,
        UUID providerPartyId,
        String providerCode,
        ProviderKind kind,
        int version,
        int latestVersion,
        LocalDate effectiveFrom,
        LocalDate effectiveTo,
        UUID calendarId,
        ContractTerms terms,
        UUID createdBy,
        Instant createdAt,
        List<VersionRef> versions) {

    /** One version in the version list. */
    public record VersionRef(UUID contractId, int version, LocalDate effectiveFrom, LocalDate effectiveTo,
            boolean inForce) {
    }
}
