package app.mizan.postingrules.web;

import app.mizan.platform.web.Problems;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * The custom ruleset editor: draft, edit, simulate, propose (r2b 6.2 P1-P3).
 */
@RestController
@Tag(name = "Posting rules", description = "Versioned posting rulesets of the current legal entity (read-only in R1)")
public class RulesetEditorController {

    private final app.mizan.postingrules.internal.RulesetEditor editor;

    RulesetEditorController(app.mizan.postingrules.internal.RulesetEditor editor) {
        this.editor = editor;
    }

    @PostMapping("/api/posting-rulesets")
    @app.mizan.platform.web.Idempotent
    @org.springframework.web.bind.annotation.ResponseStatus(org.springframework.http.HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('rules:author')")
    @Operation(summary = "Create a DRAFT custom ruleset", description = "r2b P1..P3 (docs/spec/r2b.md 6.2).")
    public PostingRulesetDetail create(
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestBody CreateRulesetRequest request) {
        return editor.create(request);
    }

    @PutMapping("/api/posting-rulesets/{id}")
    @PreAuthorize("hasAuthority('rules:author')")
    @Operation(summary = "Edit a DRAFT or SIMULATED ruleset", description = "r2b P1..P3 (docs/spec/r2b.md 6.2).")
    public PostingRulesetDetail update(
            @PathVariable("id") UUID id,
            @RequestHeader(name = "If-Match", required = false) String ifMatch,
            @RequestBody UpdateRulesetRequest request) {
        return editor.update(id, Problems.ifMatchVersion(ifMatch), request == null ? null : request.definition());
    }

    @PostMapping("/api/posting-rulesets/{id}/transitions")
    @PreAuthorize("hasAuthority('rules:author')")
    @Operation(summary = "Simulate or propose a ruleset", description = "r2b P1..P3 (docs/spec/r2b.md 6.2).")
    public PostingRulesetDetail transition(
            @PathVariable("id") UUID id,
            @RequestHeader(name = "If-Match", required = false) String ifMatch,
            @RequestBody RulesetTransitionRequest request) {
        return editor.transition(id, Problems.ifMatchVersion(ifMatch), request);
    }
}
