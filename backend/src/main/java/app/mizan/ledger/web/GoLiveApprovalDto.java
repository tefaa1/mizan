package app.mizan.ledger.web;

import java.time.Instant;
import java.util.UUID;

/** The GO_LIVE approval request of the entity (pending or decided), decided through the approvals inbox. */
public record GoLiveApprovalDto(UUID requestId, String state, UUID makerId, Instant submittedAt) {
}
