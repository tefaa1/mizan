package app.mizan.intake.ai;

import app.mizan.ai.ConditionalOnAiEnabled;
import app.mizan.intake.web.IntakeOpenApi;
import app.mizan.intake.web.IntakePermissions;
import app.mizan.platform.web.Idempotent;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** The one endpoint of feature A; it does not exist when {@code app.ai.mode} is {@code off}. */
@RestController
@ConditionalOnAiEnabled
@RequestMapping("/api/import-files")
@Tag(name = IntakeOpenApi.TAG, description = IntakeOpenApi.TAG_DESCRIPTION)
public class TemplateDraftController {

    /** @param state always {@code QUEUED}; progress is on the SSE topic {@code ai-trace} and in {@code aiDraft} */
    public record TemplateDraftAccepted(UUID correlationId, UUID importFileId, String state, int attempt,
            int maxAttempts) {
    }

    private final TemplateDraftService service;

    public TemplateDraftController(TemplateDraftService service) {
        this.service = service;
    }

    @PostMapping("/{id}/template-draft")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Idempotent
    @PreAuthorize(IntakePermissions.HAS_TEMPLATES_AUTHOR)
    @Operation(summary = "Draft a template for a NEEDS_MAPPING file with AI",
            description = "Queues intake.draft-template. The model proposes from a masked copy, Java validates every "
                    + "binding and the oracle must accept the real file; the result is a DRAFT a person activates. 409 "
                    + "ai-disabled (switch), ai_budget_exhausted, not_awaiting_mapping, draft_in_progress, "
                    + "draft_limit_reached; 422 kind_not_supported.",
            parameters = @Parameter(name = IntakeOpenApi.IDEMPOTENCY_KEY, in = ParameterIn.HEADER, required = true,
                    description = IntakeOpenApi.IDEMPOTENCY_KEY_DESCRIPTION,
                    schema = @Schema(type = "string", maxLength = 128)))
    public TemplateDraftAccepted draft(@PathVariable UUID id) {
        return service.request(id);
    }
}
