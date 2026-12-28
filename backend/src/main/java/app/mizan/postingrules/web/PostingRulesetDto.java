package app.mizan.postingrules.web;

import app.mizan.postingrules.RulesetKind;
import app.mizan.postingrules.RulesetPurpose;
import app.mizan.postingrules.RulesetState;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/**
 * A ruleset version with its definition (screen 21, read-only in R1): the JSON document (docs/spec/ledger.md 9.2) and a
 * per-rule summary. {@code version} is the row's optimistic-concurrency version (ETag), not {@code versionNo}.
 */
public record PostingRulesetDto(
        UUID id,
        String code,
        int versionNo,
        String nameEn,
        String nameAr,
        String countryPack,
        RulesetKind kind,
        RulesetPurpose purpose,
        RulesetState state,
        LocalDate effectiveFrom,
        LocalDate effectiveTo,
        String definitionSha256,
        UUID basedOnId,
        Instant createdAt,
        JsonNode definition,
        List<PostingRuleSummaryDto> rules,
        int version) {
}
