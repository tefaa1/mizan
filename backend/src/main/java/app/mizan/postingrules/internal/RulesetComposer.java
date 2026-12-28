package app.mizan.postingrules.internal;

import app.mizan.ledger.BusinessEventTypes;
import app.mizan.ledger.JournalComposer;
import app.mizan.postingrules.RulesetPurpose;
import app.mizan.postingrules.internal.ast.Rule;
import app.mizan.postingrules.internal.ast.RulesetDef;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The ledger's {@link JournalComposer} (docs/spec/ledger.md 9.3): picks the entity's ruleset of the event's purpose
 * effective on the document date, the one rule of the event type whose condition holds, and evaluates it. Reads only
 * its own table; parsed definitions are cached by (id, definition hash).
 */
@Component
class RulesetComposer implements JournalComposer {

    /** A ruleset version effective on a date. */
    record Effective(UUID id, int versionNo, String sha256, JsonNode definition) {
    }

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final ConcurrentMap<String, RulesetDef> cache = new ConcurrentHashMap<>();

    RulesetComposer(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    public Composition compose(EventToPost event) {
        return compose(event, null);
    }

    /**
     * Composes with the given ruleset definition (the simulator, r2b P3) or, when {@code override} is null, the
     * entity's ruleset effective at the document date.
     */
    Composition compose(EventToPost original, Effective override) {
        EventToPost event = withFunctionalCurrency(original);
        RulesetPurpose purpose = BusinessEventTypes.GO_LIVE_APPROVED.equals(event.eventType())
                ? RulesetPurpose.OPENING : RulesetPurpose.STANDARD;
        Optional<Effective> effective = override != null ? Optional.of(override)
                : effective(event.entityId(), purpose, event.documentDate());
        if (effective.isEmpty()) {
            return new Rejected("no_ruleset", "no " + purpose + " ruleset is effective on " + event.documentDate());
        }
        Effective ruleset = effective.get();
        RulesetDef def;
        try {
            def = cache.computeIfAbsent(ruleset.id() + ":" + ruleset.sha256(),
                    k -> RulesetParser.parse(ruleset.definition()).orThrow());
        } catch (IllegalArgumentException e) {
            return new Rejected("ruleset_invalid", "ruleset " + ruleset.id() + " does not parse");
        }
        try {
            List<Rule> candidates = def.rulesFor(event.eventType()).stream()
                    .filter(rule -> Evaluator.applies(rule, event.payload()))
                    .toList();
            if (candidates.isEmpty()) {
                return new Rejected("no_rule", "no rule of " + def.code() + " posts " + event.eventType());
            }
            if (candidates.size() > 1) {
                return new Rejected("ambiguous_rule", "rules " + candidates.stream().map(Rule::id).toList()
                        + " all apply to " + event.eventType());
            }
            Rule rule = candidates.getFirst();
            return switch (rule) {
                case Rule.ReverseRule reverse -> new ReverseEvent(Evaluator.render(reverse.eventKey(), event.payload()),
                        Evaluator.render(reverse.description(), event.payload()));
                case Rule.LineRule lines -> {
                    List<LineDraft> drafts = Evaluator.lines(lines, event.payload());
                    if (drafts.isEmpty()) {
                        yield new NothingToPost("all lines are zero (" + rule.id() + ")");
                    }
                    yield new Post(new JournalDraft(ruleset.id(), ruleset.versionNo(), rule.id(),
                            Evaluator.render(lines.description(), event.payload()), drafts, lines.journalKind()));
                }
            };
        } catch (Evaluator.EvaluationException e) {
            return new Rejected(e.code(), e.getMessage());
        }
    }

    /**
     * Rules may name the entity's functional currency as {@code $.functionalCurrency} (R2a reverse-charge VAT lines):
     * the member is added to an object payload that does not carry it.
     */
    static EventToPost withFunctionalCurrency(EventToPost e) {
        if (!(e.payload() instanceof tools.jackson.databind.node.ObjectNode object) || object.has("functionalCurrency")) {
            return e;
        }
        tools.jackson.databind.node.ObjectNode copy = object.deepCopy();
        copy.put("functionalCurrency", e.functionalCurrency());
        return new EventToPost(e.id(), e.entityId(), e.functionalCurrency(), e.eventType(), e.eventKey(),
                e.documentDate(), e.sourceModule(), e.sourceType(), e.sourceId(), copy, e.generation());
    }

    Optional<Effective> effective(UUID entityId, RulesetPurpose purpose, LocalDate documentDate) {
        return jdbc.sql("""
                        select id, version_no, definition_sha256, definition::text as definition
                        from posting.posting_ruleset
                        where entity_id = :entity and purpose = :purpose and state in ('ACTIVE', 'SUPERSEDED')
                          and effective_from <= :documentDate
                          and (effective_to is null or :documentDate <= effective_to)
                        order by effective_from desc, version_no desc
                        limit 1
                        """)
                .param("entity", entityId)
                .param("purpose", purpose.name())
                .param("documentDate", documentDate)
                .query((rs, n) -> new Effective(rs.getObject("id", UUID.class), rs.getInt("version_no"),
                        rs.getString("definition_sha256"), json.readTree(rs.getString("definition"))))
                .optional();
    }
}
