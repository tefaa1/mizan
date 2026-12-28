package app.mizan.settlement;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Payload of {@code MarketplaceStatementVerified:{statementId}} (r2c 4.1, 4.4): a marketplace statement (Souqly) with
 * the sales recognized on the statement. Component amounts positive, {@code netMinor} signed; {@code payoutRef} = the
 * statement ref.
 */
public record MarketplaceStatementVerified(
        UUID statementId,
        String statementKey,
        UUID providerPartyId,
        String providerCode,
        LocalDate statementDate,
        LocalDate periodStart,
        LocalDate periodEnd,
        String payoutRef,
        long netMinor,
        List<Item> sales,
        List<Item> returns,
        List<Reimbursement> reimbursements,
        List<Fee> fees,
        List<ReserveHeld> reserveHeld,
        List<WalletStatementVerified.CarryForward> reserveReleased,
        List<WalletStatementVerified.CarryForward> carryForward) {

    public static final String EVENT_TYPE = "MarketplaceStatementVerified";

    public record Item(UUID lineId, String orderRef, Integer lineNo, String sku, int qty, long grossMinor,
            long netMinor, long vatMinor, String taxCode, long costMinor) {
    }

    public record Reimbursement(UUID lineId, String orderRef, long amountMinor) {
    }

    public record Fee(UUID lineId, String orderRef, String feeType, long netMinor, long vatMinor) {
    }

    public record ReserveHeld(UUID lineId, long amountMinor) {
    }
}
