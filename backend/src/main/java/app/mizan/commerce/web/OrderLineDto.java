package app.mizan.commerce.web;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import java.util.UUID;

/**
 * An order line with the quantities its shipments moved: shipped on FORWARD shipments, delivered to the customer and
 * collected back (exchanges, return pickups). Amounts are VAT-inclusive gross, net and VAT in minor units of the order
 * currency.
 */
public record OrderLineDto(
        @NotNull UUID id,
        @Positive int lineNo,
        @NotBlank String sku,
        UUID productId,
        @NotBlank String title,
        @Positive int qty,
        @PositiveOrZero long unitPriceMinor,
        @PositiveOrZero long discountMinor,
        @PositiveOrZero long grossMinor,
        @PositiveOrZero long netMinor,
        @PositiveOrZero long vatMinor,
        @NotBlank String taxCode,
        @Min(0) @Max(10000) int vatRateBp,
        @PositiveOrZero int shippedQty,
        @PositiveOrZero int deliveredQty,
        @PositiveOrZero int returnedQty) {
}
