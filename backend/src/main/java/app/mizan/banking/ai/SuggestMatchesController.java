package app.mizan.banking.ai;

import app.mizan.ai.ConditionalOnAiEnabled;
import app.mizan.platform.entity.EntityContext;
import app.mizan.platform.security.CurrentUser;
import app.mizan.platform.web.Idempotent;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Match suggestions for leftovers (screen 11); the route does not exist when AI is off. */
@RestController
@ConditionalOnAiEnabled
@Tag(name = "Banking")
public class SuggestMatchesController {

    /** @param bankLineIds 1 to 25 leftovers of the current entity */
    public record SuggestMatchesRequest(@NotEmpty List<@NotNull UUID> bankLineIds) {
    }

    /** @param state always {@code QUEUED}; progress arrives on the topics {@code ai-trace} and {@code matching} */
    public record SuggestMatchesResponse(UUID correlationId, List<UUID> bankLineIds, String state) {
    }

    private final EntityContext entity;
    private final CurrentUser user;
    private final MatchSuggestionService suggestions;

    public SuggestMatchesController(EntityContext entity, CurrentUser user, MatchSuggestionService suggestions) {
        this.entity = entity;
        this.user = user;
        this.suggestions = suggestions;
    }

    @PostMapping("/api/bank-lines/suggest-matches")
    @PreAuthorize("hasAuthority('matches:propose')")
    @Idempotent
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Operation(summary = "Suggest matches for leftover bank lines (AI proposes, validators decide, a person approves)",
            description = """
                    Queues one run over 1-25 leftovers and answers 202 with its correlation id. A valid suggestion \
                    becomes a PROPOSED match group of actor AI that always needs a checker; every line's result is in \
                    aiSuggestion of GET /api/bank-lines. Errors: 400 too_many_lines, 404 not_found (also when AI is \
                    off), 409 ai-disabled (member switch), 409 ai_budget_exhausted, 409 not_a_leftover (member \
                    bankLineIds), 409 suggestion_in_progress.""")
    public SuggestMatchesResponse suggest(@Valid @RequestBody SuggestMatchesRequest request) {
        UUID run = suggestions.submit(entity.requireEntityId(), request.bankLineIds(), user.userId());
        return new SuggestMatchesResponse(run, request.bankLineIds(), "QUEUED");
    }
}
