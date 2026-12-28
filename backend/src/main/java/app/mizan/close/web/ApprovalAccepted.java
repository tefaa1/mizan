package app.mizan.close.web;

import java.util.UUID;

/** 202 body of a command that opened an approval (CLOSE_WAIVER, PERIOD_REOPEN). */
public record ApprovalAccepted(UUID approvalRequestId) {
}
