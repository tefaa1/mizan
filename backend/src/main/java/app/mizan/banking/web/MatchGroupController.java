package app.mizan.banking.web;

import app.mizan.banking.ManualProposal;
import app.mizan.banking.MatchActorKind;
import app.mizan.banking.MatchGroupView;
import app.mizan.banking.Matching;
import app.mizan.banking.internal.BankingReads;
import app.mizan.platform.entity.EntityContext;
import app.mizan.platform.security.CurrentUser;
import app.mizan.platform.web.DomainException;
import app.mizan.platform.web.Problems;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Match groups: the maker's manual proposal, the checker's leased review queue and reversal (screen 11). Approving and
 * rejecting are decisions on the group's MATCH approval request ({@code POST /api/approval-requests/{id}/decisions},
 * If-Match = that request's version), which banking's approval handler accepts only from the lease holder, never from
 * the proposer.
 */
@RestController
@Tag(name = BankingApi.TAG, description = BankingApi.TAG_DESCRIPTION)
public class MatchGroupController {

    private final EntityContext entity;
    private final CurrentUser user;
    private final Matching matching;
    private final BankingReads reads;

    public MatchGroupController(EntityContext entity, CurrentUser user, Matching matching, BankingReads reads) {
        this.entity = entity;
        this.user = user;
        this.matching = matching;
        this.reads = reads;
    }

    @PostMapping("/api/match-groups")
    @PreAuthorize("hasAuthority('matches:propose')")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Propose a manual match of bank lines to open items (maker; a checker approves it)",
            description = """
                    Creates a PROPOSED group (actor HUMAN, strategy MANUAL) and its MATCH approval request; a manual \
                    proposal is never auto-approved. With resolvesMatchGroupId it replaces an ambiguous group of the \
                    same lines (that group becomes REJECTED). Errors: 404 not_found (line), 404 open_item_not_found, \
                    409 bank_line_not_unmatched, 409 allocation_exceeds_open_amount, 409 match_group_not_ambiguous, \
                    422 lines_not_same_account, 422 resolve_lines_mismatch, 422 open_item_not_matchable, 422 \
                    currency_mismatch, 422 difference_beyond_tolerance. Answers 201 with Location and ETag.""")
    public ResponseEntity<MatchGroupDto> propose(@Valid @RequestBody ProposeMatchRequest request) {
        MatchGroupView group = matching.propose(new ManualProposal(entity.requireEntityId(), request.bankLineIds(),
                request.allocations().stream().map(a -> new ManualProposal.Allocation(a.accountKey(),
                        a.openItemKey(), a.amountMinor())).toList(), request.resolvesMatchGroupId(), request.note()),
                user.userId());
        return ResponseEntity.created(URI.create("/api/match-groups/" + group.id()))
                .eTag(Problems.etag(group.version()))
                .body(dto(group));
    }

    @GetMapping("/api/match-groups/{id}")
    @PreAuthorize("hasAuthority('banking:read')")
    @Operation(summary = "A match group with its bank lines, allocations, alternatives and the caller's actions (ETag)")
    public ResponseEntity<MatchGroupDto> get(@PathVariable("id") UUID id) {
        MatchGroupView group = reads.group(entity.requireEntityId(), id)
                .orElseThrow(() -> DomainException.notFound("match_group", id));
        return ResponseEntity.ok().eTag(Problems.etag(group.version())).body(dto(group));
    }

    @PostMapping("/api/match-groups/claim-next")
    @PreAuthorize("hasAuthority('matches:approve')")
    @Operation(summary = "Lease the next proposal of the review queue to the caller (204 when nothing is waiting)",
            description = """
                    Oldest first among PROPOSED, non-ambiguous groups with a pending approval request whose lease is \
                    free or expired, never one the caller proposed, optionally of one actorKind (UPDATE ... WHERE id = (SELECT ... FOR UPDATE SKIP \
                    LOCKED LIMIT 1) RETURNING). A caller already holding a live lease gets that group back.""")
    public ResponseEntity<MatchGroupDto> claimNext(
            @RequestParam(name = "moneyAccountId", required = false) UUID moneyAccountId,
            @RequestParam(name = "actorKind", required = false) MatchActorKind actorKind) {
        return matching.claimNext(entity.requireEntityId(), user.userId(), moneyAccountId, actorKind)
                .map(g -> ResponseEntity.ok().eTag(Problems.etag(g.version())).body(dto(g)))
                .orElseGet(() -> ResponseEntity.noContent().build());
    }

    @PostMapping("/api/match-groups/{id}/claim")
    @PreAuthorize("hasAuthority('matches:approve')")
    @Operation(summary = "Lease one specific proposal to the caller",
            description = """
                    428 if_match_required, 412 stale_version, 409 lease_held (another checker holds a live lease), \
                    409 match_group_not_proposed (not PROPOSED or no pending approval), 409 match_group_ambiguous, \
                    409 segregation_of_duties (the caller proposed it). Claiming a group the caller already holds \
                    renews the lease.""")
    public ResponseEntity<MatchGroupDto> claim(
            @PathVariable("id") UUID id,
            @Parameter(description = BankingApi.IF_MATCH)
            @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch) {
        int version = Problems.ifMatchVersion(ifMatch);
        requireInEntity(id);
        MatchGroupView group = matching.claim(id, version, user.userId());
        return ResponseEntity.ok().eTag(Problems.etag(group.version())).body(dto(group));
    }

    @PostMapping("/api/match-groups/{id}/release")
    @PreAuthorize("hasAuthority('matches:approve')")
    @Operation(summary = "Give the review lease back; the proposal returns to the queue",
            description = "428 if_match_required, 412 stale_version, 409 lease_not_held.")
    public ResponseEntity<MatchGroupDto> release(
            @PathVariable("id") UUID id,
            @Parameter(description = BankingApi.IF_MATCH)
            @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch) {
        int version = Problems.ifMatchVersion(ifMatch);
        requireInEntity(id);
        MatchGroupView group = matching.release(id, version, user.userId());
        return ResponseEntity.ok().eTag(Problems.etag(group.version())).body(dto(group));
    }

    @PostMapping("/api/match-groups/{id}/reverse")
    @PreAuthorize("hasAuthority('matches:approve')")
    @Operation(summary = "Reverse an approved match: its lines return to UNMATCHED and its journal is reversed",
            description = """
                    Submits BankMatchReversed. 428 if_match_required, 412 stale_version, 409 match_not_approved, 409 \
                    match_not_posted_yet (the BankLineMatched journal is not posted yet), 409 bank_line_reconciled \
                    (the period is closed).""")
    public ResponseEntity<MatchGroupDto> reverse(
            @PathVariable("id") UUID id,
            @Parameter(description = BankingApi.IF_MATCH)
            @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
            @Valid @RequestBody ReverseMatchRequest request) {
        int version = Problems.ifMatchVersion(ifMatch);
        requireInEntity(id);
        MatchGroupView group = matching.reverse(id, version, user.userId(), request.reason());
        return ResponseEntity.ok().eTag(Problems.etag(group.version())).body(dto(group));
    }

    private void requireInEntity(UUID id) {
        reads.group(entity.requireEntityId(), id).orElseThrow(() -> DomainException.notFound("match_group", id));
    }

    private MatchGroupDto dto(MatchGroupView group) {
        return reads.groupDto(group, new BankingReads.Caller(user.userId(), user::has));
    }
}
