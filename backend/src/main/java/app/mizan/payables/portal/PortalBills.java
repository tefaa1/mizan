package app.mizan.payables.portal;

import java.util.List;
import tools.jackson.databind.JsonNode;

/**
 * Contract DTO of the R2 contracts phase (docs/spec/r2-contracts-notes.md); the owning lane may add members.
 */
public record PortalBills(
        String view,
        List<JsonNode> bills,
        List<JsonNode> statement) {
}
