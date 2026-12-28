package app.mizan.disputes.web;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Requests a write-off of what is left of an exception (exposure minus recovered), decided through the approvals inbox
 * (subject WRITE_OFF, the requester's limit, PRODUCT 4.3 step 7).
 */
public record WriteOffRequest(@NotBlank @Size(max = 500) String reason) {
}
