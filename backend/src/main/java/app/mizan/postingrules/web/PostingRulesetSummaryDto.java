package app.mizan.postingrules.web;

import app.mizan.postingrules.RulesetKind;
import app.mizan.postingrules.RulesetPurpose;
import app.mizan.postingrules.RulesetState;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/**
 * A ruleset version in a list (screen 21). {@code versionNo} is the ruleset's version number; {@code effectiveFrom}/
 * {@code effectiveTo} the document dates it applies to (ACTIVE and SUPERSEDED only).
 */
public record PostingRulesetSummaryDto(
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
        int ruleCount,
        Instant createdAt) {
}
