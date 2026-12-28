package app.mizan.commerce.web;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/**
 * One row of {@code GET /api/products}: the tenant-wide product and its standard unit cost for the request's legal
 * entity effective on the business date ({@code null} when the entity has no cost for the SKU).
 */
public record ProductDto(
        @NotNull UUID id,
        @NotBlank @Size(max = 64) String sku,
        @NotBlank String nameEn,
        String nameAr,
        String category,
        @PositiveOrZero Integer grams,
        String taxCode,
        @PositiveOrZero Long listPriceMinor,
        @Pattern(regexp = "^[A-Z]{3}$") String listPriceCurrency,
        boolean active,
        @PositiveOrZero Long unitCostMinor,
        @Pattern(regexp = "^[A-Z]{3}$") String costCurrency,
        LocalDate costEffectiveFrom,
        @JsonInclude(JsonInclude.Include.NON_NULL)
        @Schema(description = "Only with include=costs: every cost row of the entity, oldest first")
        List<CostEntry> costHistory) {

    /** One {@code commerce.product_cost} revision; {@code components} explains a LANDED cost (r2c 3.2). */
    public record CostEntry(LocalDate effectiveFrom, int revision, long unitCostMinor, String source,
            String consignmentRef, JsonNode components) {
    }
}
