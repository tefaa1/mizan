package app.mizan.payables.web;

import java.util.UUID;

/**
 * Contract DTO of the R2 contracts phase (docs/spec/r2-contracts-notes.md); the owning lane may add members.
 */
public record AllocationDto(
        UUID billId,
        String openItemKey,
        String accountKey,
        long amountMinor,
        long discountMinor,
        long whtMinor,
        Long whtBaseMinor,
        String whtTaxCode) {
}
