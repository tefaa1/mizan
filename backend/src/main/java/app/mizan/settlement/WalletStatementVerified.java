package app.mizan.settlement;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Payload of {@code WalletStatementVerified:{statementId}} (r2c 4.1, 4.2): a platform-wallet statement (Salla) verified
 * line by line. Amounts are minor units of the entity's functional currency, positive.
 *
 * @param deficitMinor {@code max(0, -closingMinor)}: owed to the provider, opens {@code PROVIDER_AP:{statementKey}}
 */
public record WalletStatementVerified(
        UUID statementId,
        String statementKey,
        UUID providerPartyId,
        String providerCode,
        LocalDate statementDate,
        LocalDate periodStart,
        LocalDate periodEnd,
        long openingMinor,
        long closingMinor,
        List<Credit> credits,
        List<Fee> fees,
        List<Payout> payouts,
        List<CarryForward> carryForward,
        long deficitMinor) {

    public static final String EVENT_TYPE = "WalletStatementVerified";

    /** COD_CREDIT (awb, shipment) or PAYMENT_CREDIT (transactionRef). */
    public record Credit(UUID lineId, String kind, String awb, UUID shipmentId, UUID orderId, String transactionRef,
            long amountMinor) {
    }

    /** A fee with its account key (COURIER_FEES_DELIVERY, COURIER_FEES_RETURN or PLATFORM_FEES). */
    public record Fee(UUID lineId, String feeType, String feeAccountKey, String awb, UUID orderId, long netMinor,
            long vatMinor) {
    }

    public record Payout(UUID lineId, String payoutRef, LocalDate payoutDate, long amountMinor) {
    }

    /** An earlier statement's deficit recovered from this cycle. */
    public record CarryForward(UUID lineId, String fromStatementKey, long amountMinor) {
    }
}
