package app.mizan.settlement.web;

import app.mizan.settlement.FeeType;
import app.mizan.settlement.LineRole;
import app.mizan.settlement.MatchMethod;
import app.mizan.settlement.SettlementExceptionType;
import app.mizan.settlement.SettlementLineStatus;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * One line of {@code GET /api/statements/{id}/settlement}: a row of {@code settlement.v_settlement_line}. Amounts are
 * minor units of {@code currency}; fees are net of VAT; expected members are null when the line has no expectation
 * (unmatched, or no contract priced it).
 *
 * @param codCollectedMinor COD credited on the line (signed)
 * @param expectedCodMinor  explained expected COD
 * @param varianceMinor     expected net minus printed net (positive = the merchant received less than expected)
 */
public record SettlementLineView(
        UUID id,
        UUID statementLineId,
        int lineNo,
        LineRole role,
        String awb,
        String orderNumber,
        UUID shipmentId,
        UUID carrierPartyId,
        MatchMethod matchMethod,
        SettlementLineStatus status,
        String statementStatus,
        String shipmentStatus,
        long codCollectedMinor,
        Long expectedCodMinor,
        Map<FeeType, FeeCheck> fees,
        long chargedVatMinor,
        Long expectedVatMinor,
        long netMinor,
        Long varianceMinor,
        List<SettlementExceptionType> exceptionTypes,
        String currency,
        String lineKind,
        String transactionRef,
        String caseRef,
        String payoutRef,
        String sku,
        Integer qty,
        String openItemKey) {

    /** One fee type of the line: charged against expected, each net of VAT with its VAT. */
    public record FeeCheck(long chargedMinor, Long expectedMinor, long chargedVatMinor, Long expectedVatMinor) {
    }
}
