package app.mizan.banking.web;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** Why an approved match is reversed ({@code POST /api/match-groups/{id}/reverse}); kept on the group and audited. */
public record ReverseMatchRequest(@NotBlank @Size(max = 500) String reason) {
}
