package app.mizan.banking.web;

/**
 * What the signed-in user may do with the group now (permissions, segregation of duties, state and lease), so the
 * workbench can disable buttons; the server checks again on every command.
 *
 * @param canApprove the caller holds the lease, may approve, and is not the proposer (approve and reject go through
 *                   {@code POST /api/approval-requests/{approvalRequestId}/decisions})
 * @param canResolve the group is ambiguous and the caller may propose (a manual proposal with
 *                   {@code resolvesMatchGroupId})
 */
public record MatchGroupActionsDto(boolean canClaim, boolean canRelease, boolean canApprove, boolean canReject,
        boolean canReverse, boolean canResolve) {
}
