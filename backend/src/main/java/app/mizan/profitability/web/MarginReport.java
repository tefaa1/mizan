package app.mizan.profitability.web;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * E3 answer, r2c 6.2 {@code MarginCubeDto} (contract DTO of the R2 contracts phase with PRF's added members).
 * {@code groupBy} = the dims joined by commas. Each row: {@code keys{<dim>: value}} (provider and carrier as
 * {@code {id, code}}), {@code grouping{<dim>: boolean}} (true on a subtotal of that dimension), {@code orders, units,
 * revenueMinor, returnsMinor, cogsMinor, shippingFeeMinor, returnFeeMinor, codFeeMinor, paymentFeeMinor,
 * platformFeeMinor, marketplaceFeeMinor, chargebackMinor, adSpendMinor, otherMinor, contributionMinor, marginBp
 * (null when revenue + returns is not positive), estimatedMinor, allocatedMinor}; {@code totals} has the measures.
 */
public record MarginReport(
        LocalDate from,
        LocalDate to,
        String groupBy,
        String currency,
        List<Map<String, Object>> rows,
        Map<String, Object> totals,
        List<String> dims,
        String mode,
        String dateBasis,
        int rowCap,
        boolean truncated) {
}
