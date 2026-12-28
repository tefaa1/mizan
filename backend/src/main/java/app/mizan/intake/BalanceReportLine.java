package app.mizan.intake;

import java.time.LocalDate;

/** One parcel of a provider's reported balance (r2a 2.8, courier balance tie-out). */
public record BalanceReportLine(int lineNo, String currency, LocalDate txnDate, String awb, String orderNumber,
        String status, long amountMinor) implements R2Line {

    public BalanceReportLine {
        Lines.requireLineNo(lineNo);
        Lines.requireCurrency(currency);
    }

    @Override
    public LineType lineType() {
        return LineType.BALANCE;
    }

    @Override
    public String reference() {
        return orderNumber;
    }

    @Override
    public String description() {
        return status;
    }

    @Override
    public StatementKind kind() {
        return StatementKind.BALANCE_REPORT;
    }

    @Override
    public String baseKey() {
        return "AWB:" + (awb == null ? "-" : awb.toUpperCase(java.util.Locale.ROOT).replaceAll("[^0-9A-Z]", ""));
    }
}
