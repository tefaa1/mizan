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
import java.util.List;
import java.util.UUID;

/**
 * {@code GET /api/orders/{id}}: the order with its lines and shipments. Amounts are minor units of {@code currency};
 * {@code totalMinor = subtotalMinor + shippingGrossMinor}, {@code taxMinor} is the VAT of lines and shipping.
 * {@code version} is the optimistic-concurrency version (ETag of later commands).
 */
public record OrderDetail(
        @NotNull UUID id,
        @NotNull UUID entityId,
        @NotBlank @Size(max = 64) String orderNumber,
        @NotBlank @Size(max = 64) String externalId,
        @NotBlank String channel,
        @NotBlank String source,
        @NotNull Instant orderedAt,
        @NotNull LocalDate orderedOn,
        @NotNull PaymentMethod paymentMethod,
        @NotNull OrderStatus status,
        boolean referenceOnly,
        @NotNull @Pattern(regexp = "^[A-Z]{3}$") String currency,
        @PositiveOrZero long subtotalMinor,
        @PositiveOrZero long discountMinor,
        @PositiveOrZero long shippingGrossMinor,
        @PositiveOrZero long shippingVatMinor,
        @PositiveOrZero long taxMinor,
        @PositiveOrZero long totalMinor,
        @Size(max = 64) String customerLabel,
        String governorate,
        String city,
        @NotNull List<String> tags,
        String note,
        Instant cancelledAt,
        String cancelReason,
        @NotNull List<OrderLineDto> lines,
        @NotNull List<ShipmentSummary> shipments,
        @PositiveOrZero int version) {
}
