package app.mizan.disputes.web;

import jakarta.validation.constraints.Size;

/**
 * Optional body of {@code POST /api/claims/{id}/lines/{exceptionId}/accept-rejection}: the finance manager accepts that
 * the rejected (or, for a PARTIAL decision, the refused) amount will not be recovered. Nothing is booked; a loss goes
 * through a write-off request instead.
 */
public record AcceptRejectionRequest(@Size(max = 1000) String note) {
}
