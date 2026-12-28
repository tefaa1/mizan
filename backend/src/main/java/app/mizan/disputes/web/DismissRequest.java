package app.mizan.disputes.web;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** Dismisses an OPEN exception (PRODUCT 4.3 step 2: "dismisses it with a reason"). */
public record DismissRequest(@NotBlank @Size(max = 500) String reason) {
}
