package app.mizan.postingrules.internal.ast;

import app.mizan.postingrules.RulesetPurpose;
import java.util.List;
import java.util.Objects;

/** A parsed ruleset definition (format 1). */
public record RulesetDef(int format, String code, String countryPack, RulesetPurpose purpose, List<Rule> rules) {

    public RulesetDef {
        Objects.requireNonNull(code, "code");
        Objects.requireNonNull(purpose, "purpose");
        rules = List.copyOf(rules);
    }

    /** The rules for {@code eventType}, in definition order. */
    public List<Rule> rulesFor(String eventType) {
        return rules.stream().filter(rule -> rule.event().equals(eventType)).toList();
    }
}
