package app.mizan.postingrules.web;

import tools.jackson.databind.JsonNode;

/**
 * Contract DTO of the R2 contracts phase (docs/spec/r2-contracts-notes.md); the owning lane may add members.
 */
public record UpdateRulesetRequest(
        JsonNode definition) {
}
