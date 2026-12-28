package app.mizan.commerce;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Writes the product catalog and the standard unit costs: the SKU cost import and the seed builder use it. Needs a bound
 * tenant; {@link #recordCosts} also needs the entity in scope ({@code EntityScope.runWithAll} for seed builders). Joins
 * the caller's transaction. Contract only in the contracts phase: the build phase delivers the implementation.
 */
public interface ProductCatalog {

    /**
     * Creates or updates products by SKU (tenant-wide; the SKU is canonicalised to upper case). An update changes names,
     * category, grams, tax code and list price and bumps the version; it is audited as {@code commerce.product_updated},
     * a creation as {@code commerce.product_created}.
     *
     * @return the product id of every given SKU (canonical form)
     */
    Map<String, UUID> upsertProducts(List<ProductUpsert> products);

    /**
     * Appends standard unit costs for one legal entity. Append-only: a cost for a SKU and date that already has one
     * becomes the next revision; an identical repeat (same amount, currency and source reference as the latest revision)
     * is skipped, so re-running an import is a no-op. Unknown SKUs are rejected with {@code 422 unknown_sku}.
     *
     * @return the number of cost rows written
     */
    int recordCosts(UUID entityId, List<ProductCostEntry> costs);
}
