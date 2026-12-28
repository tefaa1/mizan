package app.mizan.intake;

import java.time.LocalDate;
import java.util.Set;

/**
 * A marketplace settlement statement line (r2c 3.3). {@code orderLineNo} is the marketplace order's line number (the
 * spec's {@code lineNo}, renamed because {@code lineNo} is the statement line's position). {@code amountMinor} is the
 * signed effect on the merchant's balance (sales and reimbursements +, returns, fees and reserves held -).
 */
public record MarketplaceLine(int lineNo, LineType lineType, LocalDate txnDate, String orderRef, Integer orderLineNo,
        String sku, Integer qty, long grossMinor, String feeType, long feeNetMinor, long feeVatMinor,
        String reference, String currency, long amountMinor) implements R2Line {

    public static final Set<LineType> TYPES = Set.of(LineType.SALE, LineType.RETURN, LineType.REIMBURSEMENT,
            LineType.FEE, LineType.RESERVE_HELD, LineType.RESERVE_RELEASED, LineType.CARRY_FORWARD,
            LineType.ADJUSTMENT);

    public MarketplaceLine {
        Lines.requireLineNo(lineNo);
        Lines.requireCurrency(currency);
        if (!TYPES.contains(lineType)) {
            throw new IllegalArgumentException("Not a marketplace line type: " + lineType);
        }
    }

    /** The signed amount of a line of {@code type}. */
    public static long signed(LineType type, long grossMinor, long feeNetMinor, long feeVatMinor) {
        return switch (type) {
            case SALE, REIMBURSEMENT, RESERVE_RELEASED -> Math.abs(grossMinor);
            case RETURN, RESERVE_HELD -> -Math.abs(grossMinor);
            case FEE -> -(Math.abs(feeNetMinor) + Math.abs(feeVatMinor));
            default -> grossMinor;
        };
    }

    @Override
    public String description() {
        return feeType;
    }

    @Override
    public StatementKind kind() {
        return StatementKind.MARKETPLACE;
    }

    @Override
    public String baseKey() {
        return lineType + ":" + (orderRef != null ? orderRef : "-") + ":" + (orderLineNo != null ? orderLineNo : "")
                + ":" + (feeType != null ? feeType : "") + ":" + (reference != null ? reference : "");
    }
}
