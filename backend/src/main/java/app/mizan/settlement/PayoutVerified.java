package app.mizan.settlement;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Payload of {@code PayoutVerified:{statementId}} (r2c 4.1, 4.3): a card-gateway or BNPL payout verified line by line.
 * Component amounts are positive; {@code netMinor} is signed (negative: owed to the provider). Balance: net = captures -
 * fees - fee VAT - refunds - chargebacks - chargeback fees - their VAT + reversals + fee refunds - carry-forward.
 */
public record PayoutVerified(
        UUID statementId,
        String statementKey,
        UUID providerPartyId,
        String providerCode,
        String payoutRef,
        LocalDate statementDate,
        LocalDate payoutDate,
        long netMinor,
        List<Capture> captures,
        List<Refund> refunds,
        List<Chargeback> chargebacks,
        List<ChargebackReversal> chargebackReversals,
        List<ChargebackFee> chargebackFees,
        List<FeeRefund> feeRefunds,
        List<WalletStatementVerified.CarryForward> carryForward) {

    public static final String EVENT_TYPE = "PayoutVerified";

    public record Capture(UUID lineId, String transactionRef, UUID orderId, long grossMinor, long feeMinor,
            long feeVatMinor) {
    }

    public record Refund(UUID lineId, String transactionRef, String parentTransactionRef, UUID orderId,
            long grossMinor, long feeMinor, long feeVatMinor) {
    }

    public record Chargeback(UUID lineId, String caseRef, String transactionRef, UUID orderId, long amountMinor) {
    }

    public record ChargebackReversal(UUID lineId, String caseRef, UUID orderId, long amountMinor) {
    }

    public record ChargebackFee(UUID lineId, String caseRef, UUID orderId, long feeMinor, long feeVatMinor) {
    }

    public record FeeRefund(UUID lineId, String reference, long feeMinor, long feeVatMinor) {
    }

    /** The r2c 4.3 balance of the components. */
    public static long computedNet(List<Capture> captures, List<Refund> refunds, List<Chargeback> chargebacks,
            List<ChargebackReversal> reversals, List<ChargebackFee> chargebackFees, List<FeeRefund> feeRefunds,
            List<WalletStatementVerified.CarryForward> carryForward) {
        long net = 0;
        for (Capture c : captures) {
            net += c.grossMinor() - c.feeMinor() - c.feeVatMinor();
        }
        for (Refund r : refunds) {
            net -= r.grossMinor() + r.feeMinor() + r.feeVatMinor();
        }
        for (Chargeback c : chargebacks) {
            net -= c.amountMinor();
        }
        for (ChargebackReversal r : reversals) {
            net += r.amountMinor();
        }
        for (ChargebackFee f : chargebackFees) {
            net -= f.feeMinor() + f.feeVatMinor();
        }
        for (FeeRefund f : feeRefunds) {
            net += f.feeMinor() + f.feeVatMinor();
        }
        for (WalletStatementVerified.CarryForward c : carryForward) {
            net -= c.amountMinor();
        }
        return net;
    }
}
