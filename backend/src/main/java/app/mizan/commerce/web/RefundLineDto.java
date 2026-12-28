package app.mizan.commerce.web;

import java.util.UUID;

/**
 * Contract DTO of the R2 contracts phase (docs/spec/r2-contracts-notes.md); the owning lane may add members.
 */
public record RefundLineDto(
        UUID orderLineId,
        String sku,
        int qty,
        long netMinor,
        long vatMinor,
        String taxCode,
        boolean restock) {
}
