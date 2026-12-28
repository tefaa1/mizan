package app.mizan.intake;

import java.time.LocalDate;
import java.util.Set;

/**
 * One denomination of a cash count (r2a 2.7): {@code amountMinor = denominationMinor * quantity}. The statement's
 * {@code computed_totals.countedMinor} is the sum; {@code countedAt} (ISO instant) and the cash box code repeat on each
 * line as the CSV carries them.
 */
public record CashCountLine(int lineNo, String currency, long denominationMinor, long quantity, long amountMinor,
        String moneyAccountCode, String countedAt, LocalDate countedOn) implements R2Line {

    /** EGP notes and coins in minor units (r2a 2.7). */
    public static final Set<Long> EGP_DENOMINATIONS = Set.of(20000L, 10000L, 5000L, 2000L, 1000L, 500L, 100L, 50L,
            25L);

    public CashCountLine {
        Lines.requireLineNo(lineNo);
        Lines.requireCurrency(currency);
        if ("EGP".equals(currency) && !EGP_DENOMINATIONS.contains(denominationMinor)) {
            throw new IllegalArgumentException("invalid_denomination: " + denominationMinor);
        }
        if (denominationMinor <= 0) {
            throw new IllegalArgumentException("invalid_denomination: " + denominationMinor);
        }
        Lines.requireNotNegative(quantity, "quantity");
        if (amountMinor != Math.multiplyExact(denominationMinor, quantity)) {
            throw new IllegalArgumentException("amountMinor must be denominationMinor x quantity");
        }
    }

    @Override
    public LineType lineType() {
        return LineType.COUNT;
    }

    @Override
    public LocalDate txnDate() {
        return countedOn;
    }

    @Override
    public String reference() {
        return moneyAccountCode;
    }

    @Override
    public String description() {
        return null;
    }

    @Override
    public StatementKind kind() {
        return StatementKind.CASH_COUNT;
    }

    @Override
    public String baseKey() {
        return "DENOMINATION:" + denominationMinor;
    }
}
