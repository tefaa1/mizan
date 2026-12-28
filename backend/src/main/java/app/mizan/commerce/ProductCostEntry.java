package app.mizan.commerce;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;

/**
 * One standard unit cost to record ({@link ProductCatalog#recordCosts}): {@code unitCostMinor} per unit of the SKU from
 * {@code effectiveFrom} on, in the entity's functional currency.
 *
 * @param sourceRef reference of the source, e.g. the import file id (makes a repeated import idempotent)
 */
public record ProductCostEntry(
        @NotBlank @Size(max = 64) String sku,
        @NotNull LocalDate effectiveFrom,
        @PositiveOrZero long unitCostMinor,
        @NotNull @Pattern(regexp = "^[A-Z]{3}$") String currency,
        @NotNull ProductCostSource source,
        @Size(max = 200) String sourceRef) {
}
