package app.mizan.disputes.web;

/**
 * Optional body of {@code POST /api/claims/{id}/submit}: the digits the frozen evidence pack uses (null or no body =
 * LATIN).
 */
public record SubmitClaimRequest(EvidenceDigits digits) {
}
