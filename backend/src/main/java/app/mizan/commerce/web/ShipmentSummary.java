package app.mizan.commerce.web;

import app.mizan.commerce.MoneyState;
import app.mizan.commerce.ShipmentKind;
import app.mizan.commerce.ShipmentStatus;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.time.LocalDate;
import java.util.UUID;

/**
 * One row of {@code GET /api/shipments} (and the shipments of an order). COD amounts are minor units of
 * {@code currency}: {@code expectedCodMinor} is the last COD value at or before out-for-delivery, {@code finalCodMinor}
 * what the courier reported as collected, {@code codDueMinor} what the courier owes per commerce (set at the final event).
 * A RETURN_PICKUP's COD is negative (the refund the courier paid out).
 */
public record ShipmentSummary(
        @NotNull UUID id,
        @NotBlank String awb,
        @NotNull ShipmentKind kind,
        @NotNull ShipmentStatus status,
        @NotNull MoneyState moneyState,
        @NotNull UUID orderId,
        @NotBlank String orderNumber,
        UUID providerPartyId,
        String providerCode,
        UUID carrierPartyId,
        String carrierCode,
        @NotNull @Pattern(regexp = "^[A-Z]{3}$") String currency,
        Long expectedCodMinor,
        Long finalCodMinor,
        Long codDueMinor,
        LocalDate pickedUpOn,
        LocalDate outForDeliveryOn,
        LocalDate deliveredOn,
        LocalDate returnedOn,
        String zone,
        boolean referenceOnly,
        UUID relatedShipmentId) {
}
