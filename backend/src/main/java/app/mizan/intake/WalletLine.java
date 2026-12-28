package app.mizan.intake;

import java.time.LocalDate;
import java.util.Set;

/**
 * A platform wallet statement line (r2c 3.3). {@code amountMinor} is the signed effect on the wallet balance (+ owed to
 * the merchant): credits {@code +net}, fees {@code -(net + vat)}, payouts {@code -net}, adjustments and carried
 * deficits as signed in the file. {@code balanceAfterMinor} feeds the running-balance oracle.
 */
public record WalletLine(int lineNo, LineType lineType, LocalDate txnDate, String orderRef, String awb,
        String carrierCode, String transactionRef, String feeType, long netMinor, long vatMinor, String payoutRef,
        Long balanceAfterMinor, String currency, long amountMinor) implements R2Line {

    public static final Set<LineType> TYPES = Set.of(LineType.COD_CREDIT, LineType.PAYMENT_CREDIT, LineType.FEE,
            LineType.PAYOUT, LineType.ADJUSTMENT, LineType.CARRY_FORWARD_DEFICIT);

    public WalletLine {
        Lines.requireLineNo(lineNo);
        Lines.requireCurrency(currency);
        if (!TYPES.contains(lineType)) {
            throw new IllegalArgumentException("Not a wallet line type: " + lineType);
        }
    }

    /** The signed amount of a line of {@code type} with these net and VAT amounts. */
    public static long signed(LineType type, long netMinor, long vatMinor) {
        return switch (type) {
            case COD_CREDIT, PAYMENT_CREDIT -> Math.abs(netMinor);
            case FEE -> -(Math.abs(netMinor) + Math.abs(vatMinor));
            case PAYOUT -> -Math.abs(netMinor);
            default -> netMinor;
        };
    }

    @Override
    public String reference() {
        return transactionRef != null ? transactionRef : payoutRef != null ? payoutRef : orderRef;
    }

    @Override
    public String description() {
        return feeType;
    }

    @Override
    public StatementKind kind() {
        return StatementKind.WALLET;
    }

    @Override
    public String baseKey() {
        return lineType + ":" + txnDate + ":" + (awb != null ? awb : orderRef != null ? orderRef : "-") + ":"
                + (feeType != null ? feeType : "") + ":" + (payoutRef != null ? payoutRef : "");
    }
}
