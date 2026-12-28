package app.mizan.commerce;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

/**
 * A product to create or update ({@link ProductCatalog#upsertProducts}). {@code listPriceMinor} (VAT-inclusive shelf
 * price) and {@code currency} come together or not at all.
 */
public record ProductUpsert(
        @NotBlank @Size(max = 64) String sku,
        @NotBlank @Size(max = 200) String nameEn,
        @Size(max = 200) String nameAr,
        @Pattern(regexp = "^[A-Z][A-Z0-9_]*$") String category,
        @PositiveOrZero Integer grams,
        @Size(max = 32) String taxCode,
        @PositiveOrZero Long listPriceMinor,
        @Pattern(regexp = "^[A-Z]{3}$") String currency) {

    public ProductUpsert {
        if ((listPriceMinor == null) != (currency == null)) {
            throw new IllegalArgumentException("listPriceMinor and currency come together");
        }
    }
}
