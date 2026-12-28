package app.mizan.intake;

import java.time.LocalDate;
import java.util.Set;

/**
 * A card-gateway or BNPL payout report line (r2c 3.3). {@code grossMinor} and {@code netMinor} are signed;
 * {@code amountMinor} = {@code netMinor}.
 */
public record PayoutLine(int lineNo, LineType lineType, LocalDate txnDate, String orderRef, String transactionRef,
        String parentTransactionRef, String caseRef, long grossMinor, long feeMinor, long feeVatMinor, long netMinor,
        String reference, String currency) implements R2Line {

    public static final Set<LineType> TYPES = Set.of(LineType.CAPTURE, LineType.REFUND, LineType.CHARGEBACK,
            LineType.CHARGEBACK_REVERSAL, LineType.CHARGEBACK_FEE, LineType.ADJUSTMENT,
            LineType.CARRY_FORWARD_DEFICIT);

    public PayoutLine {
        Lines.requireLineNo(lineNo);
        Lines.requireCurrency(currency);
        if (!TYPES.contains(lineType)) {
            throw new IllegalArgumentException("Not a payout line type: " + lineType);
        }
        if (lineType == LineType.REFUND && parentTransactionRef == null) {
            throw new IllegalArgumentException("A REFUND line names its capture (parentTransactionRef)");
        }
    }

    /** Row identity: {@code net = gross - fee - feeVat}. */
    public boolean identityHolds() {
        return netMinor == grossMinor - feeMinor - feeVatMinor;
    }

    @Override
    public long amountMinor() {
        return netMinor;
    }

    @Override
    public String description() {
        return caseRef;
    }

    @Override
    public StatementKind kind() {
        return StatementKind.PAYOUT;
    }

    @Override
    public String baseKey() {
        return lineType + ":" + (transactionRef != null ? transactionRef : caseRef != null ? caseRef
                : txnDate + ":" + netMinor);
    }
}
