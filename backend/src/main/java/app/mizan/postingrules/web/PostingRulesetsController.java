package app.mizan.postingrules.web;

import app.mizan.platform.entity.EntityContext;
import app.mizan.platform.web.DomainException;
import app.mizan.platform.web.PageResponse;
import app.mizan.platform.web.Problems;
import app.mizan.postingrules.RulesetKind;
import app.mizan.postingrules.RulesetPurpose;
import app.mizan.postingrules.RulesetState;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Posting rules viewer (screen 21). docs/spec/ledger.md 13. */
@RestController
@Tag(name = "Posting rules", description = "Versioned posting rulesets of the current legal entity (read-only in R1)")
public class PostingRulesetsController {

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final EntityContext entities;

    PostingRulesetsController(JdbcClient jdbc, JsonMapper json, EntityContext entities) {
        this.jdbc = jdbc;
        this.json = json;
        this.entities = entities;
    }

    @GetMapping("/api/posting-rulesets")
    @PreAuthorize("hasAuthority('rules:read')")
    @Operation(summary = "List the ruleset versions of the current entity, newest first (page is zero-based)")
    @Transactional(readOnly = true)
    public PageResponse<PostingRulesetSummaryDto> list(
            @RequestParam(name = "state", required = false) RulesetState state,
            @RequestParam(name = "purpose", required = false) RulesetPurpose purpose,
            @RequestParam(name = "page", defaultValue = "0") @Min(0) int page,
            @RequestParam(name = "size", defaultValue = "50") @Min(1) @Max(200) int size) {
        UUID entity = entities.requireEntityId();
        String where = """
                where r.entity_id = :entity
                  and (cast(:state as text) is null or r.state = cast(:state as text))
                  and (cast(:purpose as text) is null or r.purpose = cast(:purpose as text))
                """;
        String stateName = state == null ? null : state.name();
        String purposeName = purpose == null ? null : purpose.name();
        long total = jdbc.sql("select count(*) from posting.v_posting_ruleset r " + where)
                .param("entity", entity).param("state", stateName).param("purpose", purposeName)
                .query(Long.class).single();
        List<PostingRulesetSummaryDto> items = jdbc.sql("""
                        select r.id, r.code, r.version_no, r.name_en, r.name_ar, r.country_pack, r.kind, r.purpose,
                               r.state, r.effective_from, r.effective_to, r.definition_sha256, r.created_at,
                               coalesce(jsonb_array_length(r.definition -> 'rules'), 0) as rule_count
                        from posting.v_posting_ruleset r
                        """ + where + """
                        order by r.purpose, r.code, r.version_no desc
                        limit :limit offset :offset
                        """)
                .param("entity", entity).param("state", stateName).param("purpose", purposeName)
                .param("limit", size).param("offset", PageResponse.offset(page, size))
                .query((rs, n) -> new PostingRulesetSummaryDto(rs.getObject("id", UUID.class), rs.getString("code"),
                        rs.getInt("version_no"), rs.getString("name_en"), rs.getString("name_ar"),
                        rs.getString("country_pack"), RulesetKind.valueOf(rs.getString("kind")),
                        RulesetPurpose.valueOf(rs.getString("purpose")), RulesetState.valueOf(rs.getString("state")),
                        rs.getObject("effective_from", LocalDate.class), rs.getObject("effective_to", LocalDate.class),
                        rs.getString("definition_sha256"), rs.getInt("rule_count"),
                        rs.getObject("created_at", OffsetDateTime.class).toInstant()))
                .list();
        return PageResponse.of(items, page, size, total);
    }

    @GetMapping("/api/posting-rulesets/{id}")
    @PreAuthorize("hasAuthority('rules:read')")
    @Operation(summary = "Get a ruleset version with its definition (ETag: the row version)")
    @Transactional(readOnly = true)
    public ResponseEntity<PostingRulesetDto> get(@PathVariable("id") UUID id) {
        UUID entity = entities.requireEntityId();
        PostingRulesetDto dto = jdbc.sql("""
                        select r.id, r.code, r.version_no, r.name_en, r.name_ar, r.country_pack, r.kind, r.purpose,
                               r.state, r.effective_from, r.effective_to, r.definition_sha256, r.based_on_id,
                               r.created_at, r.definition::text as definition, r.version
                        from posting.posting_ruleset r
                        where r.id = :id and r.entity_id = :entity
                        """)
                .param("id", id).param("entity", entity)
                .query(this::detail)
                .optional()
                .orElseThrow(() -> new DomainException("ruleset_not_found", "Ruleset " + id + " was not found",
                        HttpStatus.NOT_FOUND));
        return ResponseEntity.ok().eTag(Problems.etag(dto.version())).body(dto);
    }

    private PostingRulesetDto detail(ResultSet rs, int n) throws SQLException {
        JsonNode definition = json.readTree(rs.getString("definition"));
        return new PostingRulesetDto(rs.getObject("id", UUID.class), rs.getString("code"), rs.getInt("version_no"),
                rs.getString("name_en"), rs.getString("name_ar"), rs.getString("country_pack"),
                RulesetKind.valueOf(rs.getString("kind")), RulesetPurpose.valueOf(rs.getString("purpose")),
                RulesetState.valueOf(rs.getString("state")), rs.getObject("effective_from", LocalDate.class),
                rs.getObject("effective_to", LocalDate.class), rs.getString("definition_sha256"),
                rs.getObject("based_on_id", UUID.class), rs.getObject("created_at", OffsetDateTime.class).toInstant(),
                definition, rules(definition), rs.getInt("version"));
    }

    /** One summary per rule, read from the definition JSON (event type, description, line count, accounts named). */
    static List<PostingRuleSummaryDto> rules(JsonNode definition) {
        List<PostingRuleSummaryDto> out = new ArrayList<>();
        for (JsonNode rule : definition.path("rules")) {
            Set<String> accounts = new LinkedHashSet<>();
            JsonNode lines = rule.path("lines");
            for (JsonNode line : lines) {
                account(line.path("account"), accounts);
                account(line.path("overflow").path("account"), accounts);
            }
            String description = rule.has("reverse") ? rule.path("reverse").path("description").asString("")
                    : rule.path("description").asString("");
            out.add(new PostingRuleSummaryDto(rule.path("id").asString(""), rule.path("event").asString(""),
                    description, lines.isArray() ? lines.size() : 0, List.copyOf(accounts)));
        }
        return out;
    }

    private static void account(JsonNode account, Set<String> out) {
        if (!account.isObject()) {
            return;
        }
        account.properties().forEach(e -> {
            JsonNode v = e.getValue();
            switch (e.getKey()) {
                case "systemKey" -> out.add(v.asString(""));
                case "code" -> out.add("code " + v.asString(""));
                case "id" -> out.add("account " + v.asString(""));
                case "systemKeyPath" -> out.add("{" + v.asString("") + "}");
                case "keyOf" -> out.add("keyOf " + (v.isString() ? v.stringValue() : v.path("path").asString("")));
                default -> {
                }
            }
        });
    }
}
