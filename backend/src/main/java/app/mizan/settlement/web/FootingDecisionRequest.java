package app.mizan.settlement.web;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** Body of {@code POST /api/statements/{id}/footing-decision}. */
public record FootingDecisionRequest(
        @NotNull FootingDecision decision,
        @NotBlank @Size(max = 500) String reason) {
}
