package app.mizan.banking.matching;

import java.time.LocalDate;
import java.util.Objects;
import java.util.UUID;

/**
 * The matching terms of one provider contract version ({@code settlement.v_contract_terms}): tolerance and lag.
 *
 * @param effectiveTo last day it applies, null while open-ended
 */
public record PartyTerms(
        UUID partyId,
        UUID contractId,
        int version,
        LocalDate effectiveFrom,
        LocalDate effectiveTo,
        long toleranceMinor,
        int toleranceBp,
        int expectedLagBd,
        int graceBd) {

    public PartyTerms {
        Objects.requireNonNull(partyId, "partyId");
        Objects.requireNonNull(effectiveFrom, "effectiveFrom");
        if (toleranceMinor < 0 || toleranceBp < 0 || expectedLagBd < 0 || graceBd < 0) {
            throw new IllegalArgumentException("Contract terms are never negative");
        }
    }

    public boolean covers(LocalDate date) {
        return !date.isBefore(effectiveFrom) && (effectiveTo == null || !date.isAfter(effectiveTo));
    }
}
