package app.mizan.postingrules.web;

import java.util.List;

/** One rule of a ruleset as the viewer lists it: the event it posts and the accounts its lines touch. */
public record PostingRuleSummaryDto(
        String ruleId,
        String eventType,
        String description,
        int lineCount,
        List<String> accounts) {
}
