package app.mizan.banking.web;

import java.util.UUID;
import tools.jackson.databind.JsonNode;

/**
 * Contract DTO of the R2 contracts phase (docs/spec/r2-contracts-notes.md); the owning lane may add members.
 */
public record BankLineCodingResult(
        UUID bankLineId,
        String state,
        String category,
        JsonNode coding,
        UUID businessEventId) {
}
