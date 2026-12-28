package app.mizan.commerce;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/**
 * Job payload of {@code commerce.apply-landed-cost} (r2c 5.3).
 *
 * <p>Contract record of the R2 contracts phase (docs/spec/r2-contracts-notes.md): members may be added, never
 * renamed or removed.
 */
public record LandedCostApplication(
        UUID entityId,
        String consignmentRef,
        UUID triggerEventId,
        LocalDate effectiveFrom,
        List<LandedCostRow> rows) {

    /** One SKU of the consignment. */
    public record LandedCostRow(
            String sku,
            long newCostMinor,
            long previousCostMinor,
            UUID previousCostRowId,
            long onHandQty,
            long consignmentQty,
            long landedUnitCostMinor,
            JsonNode components) {
    }
}
