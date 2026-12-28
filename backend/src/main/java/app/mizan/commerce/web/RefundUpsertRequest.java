package app.mizan.commerce.web;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Contract DTO of the R2 contracts phase (docs/spec/r2-contracts-notes.md); the owning lane may add members.
 */
public record RefundUpsertRequest(
        UUID orderId,
        UUID shipmentId,
        String reason,
        String method,
        LocalDate returnedOn,
        List<RefundLineDto> lines,
        long shippingRefundGrossMinor,
        String payeeKind,
        String payeeName,
        String payeeAccount,
        String payeeBankName,
        String payeeBic,
        String gatewayProviderCode,
        String gatewayRefundRef) {
}
