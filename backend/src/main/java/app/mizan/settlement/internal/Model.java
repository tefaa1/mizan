package app.mizan.settlement.internal;

import app.mizan.settlement.FeeType;
import app.mizan.settlement.LineRole;
import app.mizan.settlement.RemittanceVerified.AdjustmentKind;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** The read models of statement settlement: rows of other modules' views as settlement sees them. */
final class Model {

    private Model() {
    }

    /** A row of {@code intake.v_statement}. */
    record Statement(UUID id, UUID entityId, UUID importFileId, String kind, UUID counterpartyId,
            String statementRef, String statementKey, LocalDate statementDate, int revision,
            UUID supersedesStatementId, String state, String currency, Long declaredNetMinor, long computedNetMinor,
            int lineCount) {
    }

    /**
     * A row of {@code intake.v_statement_line} with its canonical payload read (settlement.md 6.2).
     *
     * @param awbNormalized {@code commerce.fn_normalize_awb(awb)}, null without an AWB
     * @param orderDigits   the digits of the order number (Arabic-Indic digits canonicalized), null without any
     * @param netMinor      the printed net ({@code amount_minor})
     * @param fees          charged fees net of VAT by type, zeros dropped
     * @param reference     ADJUSTMENT reference ({@code reference} column or {@code adjustmentReference})
     */
    record Line(UUID statementLineId, int lineNo, LineRole role, String awb, String awbNormalized,
            String orderNumber, String orderDigits, String carrierCode, LocalDate eventDate, String status,
            String returnReason, Integer weightGrams, String zone, long codMinor, Map<FeeType, Long> fees,
            long vatMinor, long netMinor, AdjustmentKind adjustmentKind, String reference, String openItemKey,
            String description) {

        Line {
            fees = Map.copyOf(fees);
        }

        long chargedFeesMinor() {
            return fees.values().stream().mapToLong(Long::longValue).sum();
        }

        /** The printed net disagrees with COD - fees - VAT (kept as printed, flagged in the evidence). */
        boolean printedNetMismatch() {
            return role == LineRole.PARCEL && codMinor - chargedFeesMinor() - vatMinor != netMinor;
        }
    }

    /** A row of {@code commerce.v_shipment} (the columns settlement uses). */
    record Shipment(UUID id, String awb, String awbNormalized, String orderNumber, String orderDigits,
            UUID providerPartyId, UUID carrierPartyId, String kind, String status, Long expectedCodMinor,
            Long finalCodMinor, Long codDueMinor, Long refusalFeeMinor, String returnReason,
            Integer declaredWeightGrams, String zone, String governorate, LocalDate pickedUpOn, LocalDate deliveredOn,
            LocalDate returnedOn, boolean referenceOnly, String currency) {
    }

    /** A row of {@code commerce.v_cod_change}. */
    record CodChange(int seq, String source, long oldMinor, long newMinor, boolean beforeOutForDelivery) {
    }

    /** A row of {@code commerce.v_shipment_line}. */
    record ShipmentLine(String direction, int qty, Integer deliveredQty, long grossMinor, long concessionMinor,
            Long deliveredGrossMinor) {
    }

    /** A current (HELD or POSTED) settlement line of the provider in another statement chain (duplicate checks). */
    record PriorLine(UUID id, UUID statementId, String statementKey, String awbNormalized, long codMinor,
            Map<FeeType, Long> chargedFees) {

        PriorLine {
            chargedFees = Map.copyOf(chargedFees);
        }
    }

    /** A line of the statement a revision supersedes: the lag it recorded and what it posted. */
    record PredecessorLine(UUID id, int lineNo, LineRole role, String status, UUID shipmentId, String awb,
            String awbNormalized, long codMinor, Map<FeeType, long[]> fees, long netMinor, LocalDate deliveredOn,
            Integer remitLagBd) {

        /** Charged net and VAT per fee type: {@code fees.get(type)[0]} net, {@code [1]} VAT. */
        PredecessorLine {
            fees = Map.copyOf(fees);
        }
    }

    /** The predecessor of a revision: its intake state and its settlement lines. */
    record Predecessor(Statement statement, List<PredecessorLine> lines, List<Line> adjustments) {

        Predecessor {
            lines = List.copyOf(lines);
            adjustments = List.copyOf(adjustments);
        }

        boolean hasPostedLines() {
            return lines.stream().anyMatch(l -> "POSTED".equals(l.status()));
        }

        boolean banked() {
            return "BANKED".equals(statement.state()) || "CLOSED".equals(statement.state());
        }
    }
}
