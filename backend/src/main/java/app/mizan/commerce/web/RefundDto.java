package app.mizan.commerce.web;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Contract DTO of the R2 contracts phase (docs/spec/r2-contracts-notes.md); the owning lane may add members.
 */
public record RefundDto(
        UUID id,
        String number,
        UUID orderId,
        String orderNumber,
        UUID shipmentId,
        String source,
        String state,
        String method,
        String reason,
        LocalDate requestedOn,
        LocalDate returnedOn,
        boolean outsideReturnWindow,
        List<RefundLineDto> lines,
        long shippingRefundGrossMinor,
        long totalMinor,
        String currency,
        String payeeKind,
        String payeeLast4,
        String payeeBankName,
        UUID approvalRequestId,
        LocalDate approvedOn,
        UUID paymentId,
        String paymentState,
        LocalDate paidOn,
        String cancelReason,
        int version) {
}
