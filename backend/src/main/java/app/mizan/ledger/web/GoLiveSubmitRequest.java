package app.mizan.ledger.web;

import jakarta.validation.constraints.Size;

/** Body of {@code POST /api/go-live/submit}: an optional note for the approver. */
public record GoLiveSubmitRequest(@Size(max = 500) String note) {
}
