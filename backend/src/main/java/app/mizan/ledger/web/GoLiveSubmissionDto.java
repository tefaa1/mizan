package app.mizan.ledger.web;

import app.mizan.platform.entity.GoLiveState;
import java.util.UUID;

/**
 * Result of {@code POST /api/go-live/submit}: the GO_LIVE approval request opened for the finance manager and the
 * entity's go-live state (TIED_OUT while the request is pending; APPROVED if the policy auto-approved).
 */
public record GoLiveSubmissionDto(UUID approvalRequestId, String approvalState, GoLiveState state) {
}
