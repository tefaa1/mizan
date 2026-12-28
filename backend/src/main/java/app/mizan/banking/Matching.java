package app.mizan.banking;

import java.util.Optional;
import java.util.UUID;

/**
 * Matching and the review queue (banking module API; the web controllers and the seed builder use it). Every call joins
 * the caller's transaction, is audited ({@code match.*}) and publishes {@link MatchingTopic} events after commit.
 * Approving and rejecting are not here: they are decisions on the group's MATCH approval request
 * ({@code POST /api/approval-requests/{id}/decisions}), which reach banking's {@code ApprovalSubjectHandler}.
 */
public interface Matching {

    /**
     * Proposes a manual match (PROPOSED, actor HUMAN) and opens its MATCH approval request; never auto-approved.
     *
     * @throws app.mizan.platform.web.DomainException 409 {@code bank_line_not_unmatched}, 409
     *         {@code allocation_exceeds_open_amount}, 422 {@code difference_too_large}, 422 {@code mixed_accounts}
     */
    MatchGroupView propose(ManualProposal proposal, UUID makerId);

    /**
     * Leases the oldest claimable proposal of the entity to the checker (never one the checker proposed), or empty.
     *
     * @param moneyAccountId restricts the queue to one account; null = every account of the entity
     */
    default Optional<MatchGroupView> claimNext(UUID entityId, UUID checkerId, UUID moneyAccountId) {
        return claimNext(entityId, checkerId, moneyAccountId, null);
    }

    /** {@link #claimNext(UUID, UUID, UUID)} among the proposals of one kind of proposer (null = any). */
    Optional<MatchGroupView> claimNext(UUID entityId, UUID checkerId, UUID moneyAccountId, MatchActorKind actorKind);

    /** Leases one proposal (412 {@code stale_version}, 409 {@code claimed_by_other}, 409 {@code not_in_review}). */
    MatchGroupView claim(UUID matchGroupId, int expectedVersion, UUID checkerId);

    /** Gives the lease back (409 {@code not_lease_holder}). */
    MatchGroupView release(UUID matchGroupId, int expectedVersion, UUID checkerId);

    /**
     * Reverses an APPROVED group whose journal is posted: lines back to UNMATCHED, {@code BankMatchReversed} submitted.
     *
     * @throws app.mizan.platform.web.DomainException 409 {@code match_not_posted_yet}, 409 {@code bank_line_reconciled}
     */
    MatchGroupView reverse(UUID matchGroupId, int expectedVersion, UUID userId, String reason);

    Optional<MatchGroupView> find(UUID matchGroupId);

    /**
     * One engine pass over the account's UNMATCHED lines in the caller's transaction (what one
     * {@link BankingJobs#AUTO_MATCH} job does per chunk): bank rules first, then the strategies.
     */
    AutoMatchResult autoMatch(UUID entityId, UUID moneyAccountId);
}
