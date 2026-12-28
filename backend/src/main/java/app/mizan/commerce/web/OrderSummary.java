package app.mizan.commerce.web;

import app.mizan.commerce.OrderStatus;
import app.mizan.commerce.PaymentMethod;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/**
 * One row of {@code GET /api/orders}. {@code customerLabel} is the masked label (initials and the last 3 phone digits);
 * the API never returns the customer's name or phone in R1. {@code forwardShipment} is the order's latest FORWARD
 * shipment, {@code null} before fulfillment.
 */
public record OrderSummary(
        @NotNull UUID id,
        @NotBlank @Size(max = 64) String orderNumber,
        @NotBlank @Size(max = 64) String externalId,
        @NotBlank String channel,
        @NotNull Instant orderedAt,
        @NotNull LocalDate orderedOn,
        @NotNull PaymentMethod paymentMethod,
        @NotNull OrderStatus status,
        boolean referenceOnly,
        @NotNull @Pattern(regexp = "^[A-Z]{3}$") String currency,
        @PositiveOrZero long totalMinor,
        @Size(max = 64) String customerLabel,
        String governorate,
        String city,
        @PositiveOrZero int shipmentCount,
        ShipmentRef forwardShipment) {
}
