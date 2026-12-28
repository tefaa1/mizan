package app.mizan.payables;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Payload of {@code PayrollImported} (r2a 4.2).
 *
 * <p>Contract record of the R2 contracts phase (docs/spec/r2-contracts-notes.md): members may be added, never
 * renamed or removed.
 */
public record PayrollImported(
        UUID statementId,
        String periodCode,
        LocalDate periodEnd,
        LocalDate payDate,
        String currency,
        long grossMinor,
        long employeeSiMinor,
        long employerSiMinor,
        long salaryTaxMinor,
        long netMinor,
        List<CostCenter> costCenters) {

    /** Cost per cost center. */
    public record CostCenter(
            String costCenter,
            long grossMinor,
            long employerSiMinor) {
    }
}
