package app.mizan.commerce.sync;

import app.mizan.commerce.ShipmentKind;
import app.mizan.commerce.ShipmentStatus;
import app.mizan.commerce.sync.History.CodEntry;
import app.mizan.commerce.sync.History.StatusEntry;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** A {@code commerce.shipment} row with its lines, loaded for update under the row lock (mutable working copy). */
public final class ShipmentRow {

    UUID id;
    UUID entityId;
    UUID orderId;
    UUID connectorId;
    String awb;
    String awbNormalized;
    ShipmentKind kind;
    ShipmentStatus status;
    UUID providerPartyId;
    UUID carrierPartyId;
    UUID relatedShipmentId;
    String relatedAwb;
    String currency;
    Long initialCodMinor;
    List<CodEntry> codHistory = new ArrayList<>();
    List<StatusEntry> statusHistory = new ArrayList<>();
    Long finalCodMinor;
    Long codDueMinor;
    Long refusalFeeMinor;
    String returnReason;
    Integer declaredWeightGrams;
    String governorate;
    String city;
    String zone;
    int lastSequence;
    Integer ofdSequence;
    Integer finalSequence;
    LocalDate pickedUpOn;
    LocalDate outForDeliveryOn;
    LocalDate deliveredOn;
    LocalDate returnedOn;
    LocalDate lostOn;
    Instant lastEventAt;
    LocalDate lastEventOn;
    boolean referenceOnly;
    UUID lastInboxId;
    int version;
    boolean inserted;
    List<LineRow> lines = new ArrayList<>();

    public UUID id() {
        return id;
    }

    public ShipmentStatus status() {
        return status;
    }

    public ShipmentKind kind() {
        return kind;
    }

    public Long codDueMinor() {
        return codDueMinor;
    }

    /** Frozen: the final amounts were computed (cod_due_minor is set). */
    boolean frozen() {
        return codDueMinor != null;
    }

    /** The applied final event, when the shipment is final. */
    Optional<StatusEntry> finalEntry() {
        if (finalSequence == null) {
            return Optional.empty();
        }
        return statusHistory.stream().filter(e -> e.seq() == finalSequence).findFirst();
    }

    Long expectedCod() {
        return History.expectedCod(initialCodMinor, codHistory, ofdSequence, finalSequence);
    }

    List<LineRow> out() {
        return lines.stream().filter(l -> l.direction.equals("OUT")).toList();
    }

    List<LineRow> back() {
        return lines.stream().filter(l -> l.direction.equals("BACK")).toList();
    }

    int nextLineNo() {
        return lines.stream().mapToInt(l -> l.lineNo).max().orElse(0) + 1;
    }

    /** The business date of the final event (delivered or returned on). */
    LocalDate finalOn() {
        return deliveredOn != null ? deliveredOn : returnedOn;
    }

    /** A {@code commerce.shipment_line} row (mutable working copy). */
    public static final class LineRow {
        UUID id;
        int lineNo;
        String direction;
        UUID orderLineId;
        UUID productId;
        String sku;
        int qty;
        Integer deliveredQty;
        long grossMinor;
        long concessionMinor;
        Long deliveredGrossMinor;
        Long deliveredVatMinor;
        Long deliveredNetMinor;
        String taxCode;
        Integer vatRateBp;
        Long unitCostMinor;
        Long costMinor;
        boolean inserted;
        boolean dirty;

        LineRow() {
        }

        static LineRow of(UUID id, int lineNo, String direction, UUID orderLineId, UUID productId, String sku,
                int qty, long grossMinor, String taxCode, Integer vatRateBp) {
            LineRow l = new LineRow();
            l.id = id;
            l.lineNo = lineNo;
            l.direction = direction;
            l.orderLineId = orderLineId;
            l.productId = productId;
            l.sku = sku;
            l.qty = qty;
            l.grossMinor = grossMinor;
            l.taxCode = taxCode;
            l.vatRateBp = vatRateBp;
            l.inserted = true;
            return l;
        }
    }
}
