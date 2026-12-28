package app.mizan.intake;

import java.time.LocalDate;

/**
 * One cost center of a payroll export (r2a 2.8). Identity: {@code gross = net + employeeSi + salaryTax};
 * {@code amountMinor} is the net pay.
 */
public record PayrollLine(int lineNo, String currency, LocalDate payDate, String costCenter, int headcount,
        long grossMinor, long employeeSiMinor, long employerSiMinor, long salaryTaxMinor, long netMinor)
        implements R2Line {

    public PayrollLine {
        Lines.requireLineNo(lineNo);
        Lines.requireCurrency(currency);
        Lines.requireText(costCenter, "costCenter");
        Lines.requireNotNegative(grossMinor, "grossMinor");
        Lines.requireNotNegative(employeeSiMinor, "employeeSiMinor");
        Lines.requireNotNegative(employerSiMinor, "employerSiMinor");
        Lines.requireNotNegative(salaryTaxMinor, "salaryTaxMinor");
    }

    /** The payroll identity {@code gross = net + employeeSi + salaryTax}. */
    public boolean identityHolds() {
        return grossMinor == netMinor + employeeSiMinor + salaryTaxMinor;
    }

    @Override
    public LineType lineType() {
        return LineType.PAYROLL;
    }

    @Override
    public long amountMinor() {
        return netMinor;
    }

    @Override
    public LocalDate txnDate() {
        return payDate;
    }

    @Override
    public String reference() {
        return costCenter;
    }

    @Override
    public String description() {
        return null;
    }

    @Override
    public StatementKind kind() {
        return StatementKind.PAYROLL;
    }

    @Override
    public String baseKey() {
        return "COST_CENTER:" + costCenter;
    }
}
