package app.mizan.banking.internal;

import app.mizan.banking.AutoMatchJob;
import app.mizan.banking.AutoMatchResult;
import app.mizan.banking.BankLineMatched;
import app.mizan.banking.BankLineState;
import app.mizan.banking.BankMatchReversed;
import app.mizan.banking.ItemsMatched;
import app.mizan.banking.ItemsUnmatched;
import app.mizan.banking.BankingEvents;
import app.mizan.banking.BankingJobs;
import app.mizan.banking.ManualProposal;
import app.mizan.banking.MatchActorKind;
import app.mizan.banking.MatchGroupState;
import app.mizan.banking.MatchGroupView;
import app.mizan.banking.MatchItemView;
import app.mizan.banking.MatchSide;
import app.mizan.banking.MatchStrategyKind;
import app.mizan.banking.Matching;
import app.mizan.banking.MatchingTopic;
import app.mizan.banking.MoneyAccountState;
import app.mizan.banking.MoneyAccountView;
import app.mizan.banking.matching.CandidatePool;
import app.mizan.banking.matching.LineView;
import app.mizan.banking.matching.MatchEngine;
import app.mizan.banking.matching.Solution;
import app.mizan.banking.matching.Tolerances;
import app.mizan.disputes.DisputesJobs;
import app.mizan.disputes.ExceptionDraft;
import app.mizan.disputes.ExceptionType;
import app.mizan.disputes.RaiseExceptions;
import app.mizan.ledger.BusinessEventDraft;
import app.mizan.ledger.BusinessEvents;
import app.mizan.ledger.OpenItemKeys;
import app.mizan.platform.approvals.ApprovalDecision;
import app.mizan.platform.approvals.ApprovalRef;
import app.mizan.platform.approvals.ApprovalRequestView;
import app.mizan.platform.approvals.ApprovalSubjectTypes;
import app.mizan.platform.approvals.Approvals;
import app.mizan.platform.approvals.OpenApproval;
import app.mizan.platform.audit.Actor;
import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.events.EventHub;
import app.mizan.platform.jobs.JobQueue;
import app.mizan.platform.money.Money;
import app.mizan.platform.security.SystemUsers;
import app.mizan.platform.time.AppClock;
import app.mizan.platform.web.DomainException;
import app.mizan.platform.web.Problems;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Matching, the review queue and the match approvals (docs/spec/banking.md 6.2, 7, 8, 11): the engine pass over an
 * account's UNMATCHED lines, manual proposals and the resolution of ambiguous groups, the leased queue, the decisions
 * reached through the MATCH approval request, and reversal.
 */
@Service
class MatchingService implements Matching {

    static final String FLAG_SHORT = "SHORT";

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final AppClock clock;
    private final AuditLog audit;
    private final BusinessEvents events;
    private final JobQueue jobs;
    private final Approvals approvals;
    private final SystemUsers systemUsers;
    private final MatchGroupStore store;
    private final CandidateLoader loader;
    private final Categorizer categorizer;
    private final StatementTransitions transitions;
    private final BankingSettings settings;
    private final EventHub hub;
    private final MoneyAccountService accounts;

    MatchingService(JdbcClient jdbc, JsonMapper json, AppClock clock, AuditLog audit, BusinessEvents events,
            JobQueue jobs, Approvals approvals, SystemUsers systemUsers, MatchGroupStore store, CandidateLoader loader,
            Categorizer categorizer, StatementTransitions transitions, BankingSettings settings, EventHub hub,
            MoneyAccountService accounts) {
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
        this.audit = audit;
        this.events = events;
        this.jobs = jobs;
        this.approvals = approvals;
        this.systemUsers = systemUsers;
        this.store = store;
        this.loader = loader;
        this.categorizer = categorizer;
        this.transitions = transitions;
        this.settings = settings;
        this.hub = hub;
        this.accounts = accounts;
    }

    // --- the engine pass --------------------------------------------------------------------------------------------

    @Override
    @Transactional
    public AutoMatchResult autoMatch(UUID entityId, UUID moneyAccountId) {
        long started = System.nanoTime();
        Optional<MoneyAccountView> found = accounts.find(moneyAccountId)
                .filter(a -> a.entityId().equals(entityId) && a.state() == MoneyAccountState.ACTIVE);
        if (found.isEmpty()) {
            return new AutoMatchResult(0, 0, 0, 0, 0, 0, 0, 0);
        }
        MoneyAccountView account = found.get();
        Sql.autoMatchLock(jdbc, account.id());
        Sql.allocationLock(jdbc, entityId, account.currency());
        List<BankLineRow> chunk = jdbc.sql("select " + BankLineRow.COLUMNS + """
                         from banking.bank_line l
                        where l.money_account_id = :a and l.state = 'UNMATCHED' and l.auto_match_at is null
                        order by l.value_date, l.booking_date, l.line_no, l.id
                        limit :n
                        for update skip locked
                        """)
                .param("a", account.id())
                .param("n", settings.chunkSize())
                .query(BankLineRow::map)
                .list();
        Set<UUID> statements = new LinkedHashSet<>();
        chunk.forEach(l -> statements.add(l.statementId()));

        List<BankLineRow> categorized = categorizer.categorize(account, chunk);
        Set<UUID> categorizedIds = new HashSet<>();
        categorized.forEach(l -> categorizedIds.add(l.id()));
        Map<UUID, BankLineRow> rows = new LinkedHashMap<>();
        List<LineView> lines = new ArrayList<>();
        for (BankLineRow row : chunk) {
            if (!categorizedIds.contains(row.id())) {
                rows.put(row.id(), row);
                lines.add(row.toLineView());
            }
        }

        int autoApproved = 0;
        int proposed = 0;
        int ambiguous = 0;
        List<UUID> attempted = new ArrayList<>(categorizedIds);
        Set<UUID> decidedLines = new HashSet<>();
        if (!lines.isEmpty()) {
            CandidatePool pool = loader.pool(entityId, account.currency());
            MatchEngine engine = new MatchEngine(settings.engineSettings(), System::nanoTime);
            MatchEngine.Run run = engine.run(lines, pool, store.blockedSignatures(entityId));
            for (MatchEngine.Decision decision : run.decisions()) {
                Outcome outcome = createRuleGroup(account, decision, rows);
                switch (outcome) {
                    case AUTO_APPROVED -> autoApproved++;
                    case PROPOSED -> proposed++;
                    case AMBIGUOUS -> ambiguous++;
                }
                decision.chosen().lines().forEach(l -> decidedLines.add(l.id()));
            }
            attempted.addAll(run.attempted());
        }
        if (!attempted.isEmpty()) {
            jdbc.sql("update banking.bank_line set auto_match_at = :now where id = any(cast(:ids as uuid[]))")
                    .param("now", Sql.ts(clock.instant()))
                    .param("ids", Sql.uuidArray(attempted))
                    .update();
        }
        int remaining = jdbc.sql("""
                        select count(*) from banking.bank_line
                        where money_account_id = :a and state = 'UNMATCHED' and auto_match_at is null
                        """)
                .param("a", account.id()).query(Integer.class).single();
        if (remaining > 0) {
            jobs.enqueue(BankingJobs.AUTO_MATCH, new AutoMatchJob(entityId, account.id()));
        }
        transitions.postedIfDone(statements);
        int unmatched = 0;
        for (UUID id : rows.keySet()) {
            if (!decidedLines.contains(id)) {
                unmatched++;
            }
        }
        int processed = categorized.size() + rows.size();
        hub.publish(MatchingTopic.NAME, MatchingTopic.AUTO_MATCH_PROGRESS, new MatchingTopic.AutoMatchProgress(
                account.id(), processed, autoApproved, proposed, ambiguous, categorized.size(), unmatched, remaining,
                remaining == 0));
        if (!categorized.isEmpty()) {
            hub.publish(MatchingTopic.NAME, MatchingTopic.LINES_CHANGED,
                    new MatchingTopic.LinesChanged(account.id(), null, 0, categorized.size()));
        }
        return new AutoMatchResult(processed, autoApproved, proposed, ambiguous, categorized.size(), unmatched,
                remaining, (System.nanoTime() - started) / 1_000_000);
    }

    private enum Outcome {
        AUTO_APPROVED,
        PROPOSED,
        AMBIGUOUS
    }

    private Outcome createRuleGroup(MoneyAccountView account, MatchEngine.Decision decision,
            Map<UUID, BankLineRow> rows) {
        Solution chosen = decision.chosen();
        List<BankLineRow> lines = chosen.lines().stream().map(l -> rows.get(l.id())).toList();
        Set<String> flags = new LinkedHashSet<>();
        chosen.flags().forEach(f -> flags.add(f.name()));
        Map<String, Object> evidence = new LinkedHashMap<>(decision.evidence());
        evidence.put("solution", chosen.evidence());
        evidence.put("flags", List.copyOf(flags));
        evidence.put("solutions", decision.solutions().size());
        ArrayNode alternatives = json.createArrayNode();
        for (Solution alternative : decision.alternatives()) {
            ObjectNode node = alternatives.addObject();
            ArrayNode items = node.putArray("openItems");
            for (Solution.Allocation a : alternative.allocations()) {
                items.addObject().put("accountKey", a.item().accountKey()).put("openItemKey", a.item().itemKey())
                        .put("amountMinor", a.amountMinor());
            }
            node.put("differenceMinor", alternative.differenceMinor());
            ArrayNode lineIds = node.putArray("bankLineIds");
            alternative.lines().forEach(l -> lineIds.add(l.id().toString()));
        }
        boolean ambiguous = decision.ambiguous();
        MatchGroupStore.NewGroup group = new MatchGroupStore.NewGroup(account.entityId(), account.id(),
                MatchActorKind.RULE, decision.strategy(), MatchEngine.VERSION, ambiguous, decision.complete(),
                alternatives, account.currency(), chosen.toleranceMinor(), chosen.valueDate(),
                json.valueToTree(evidence), null, null, clock.instant(), lines, chosen.allocations().stream()
                        .map(a -> new MatchGroupStore.Allocation(a.item().accountKey(), a.item().itemKey(),
                                a.item().id(), a.item().partyId(), a.amountMinor()))
                        .toList());
        UUID id = store.insert(group, null);
        Map<String, Object> data = groupData(group, id);
        data.put("ambiguous", ambiguous);
        data.put("searchComplete", decision.complete());
        data.put("flags", List.copyOf(flags));
        audit.recordForEntity(account.entityId(), Actor.rule(), "match.proposed", "match_group", id.toString(),
                (ambiguous ? "Found " + decision.solutions().size() + " solutions (ambiguous) for " : "Proposed ")
                        + describe(account, lines, decision.strategy()), data);
        if (ambiguous) {
            queueChanged(id);
            return Outcome.AMBIGUOUS;
        }
        boolean autoApprovable = decision.complete() && chosen.withinTolerance() && flags.isEmpty();
        OpenApproval request = new OpenApproval(account.entityId(), ApprovalSubjectTypes.MATCH, id, systemUsers.id(),
                Money.of(Math.abs(group.amountMinor()), account.currency()),
                describe(account, lines, decision.strategy()), approvalPayload(account, group, id));
        ApprovalRef ref = autoApprovable ? approvals.open(request) : approvals.openForReview(request);
        jdbc.sql("""
                        update banking.match_group set approval_request_id = :r
                        where id = :id and approval_request_id is null
                        """)
                .param("r", ref.requestId()).param("id", id).update();
        queueChanged(id);
        return ref.isAutoApproved() ? Outcome.AUTO_APPROVED : Outcome.PROPOSED;
    }

    // --- manual proposals -------------------------------------------------------------------------------------------

    @Override
    @Transactional
    public MatchGroupView propose(ManualProposal proposal, UUID makerId) {
        Objects.requireNonNull(makerId, "makerId");
        UUID entityId = proposal.entityId();
        List<UUID> ids = proposal.bankLineIds().stream().distinct().sorted().toList();
        List<BankLineRow> lines = jdbc.sql("select " + BankLineRow.COLUMNS + """
                         from banking.bank_line l
                        where l.id = any(cast(:ids as uuid[])) and l.entity_id = :e
                        order by l.id
                        for update
                        """)
                .param("ids", Sql.uuidArray(ids)).param("e", entityId)
                .query(BankLineRow::map).list();
        if (lines.size() != ids.size()) {
            throw DomainException.notFound("bank_line", ids.stream().filter(id -> lines.stream()
                    .noneMatch(l -> l.id().equals(id))).findFirst().orElse(null));
        }
        UUID accountId = lines.getFirst().moneyAccountId();
        String currency = lines.getFirst().currency();
        if (lines.stream().anyMatch(l -> !l.moneyAccountId().equals(accountId) || !l.currency().equals(currency))) {
            throw new DomainException("lines_not_same_account", "All bank lines of a match belong to one money account "
                    + "and currency.", HttpStatus.UNPROCESSABLE_ENTITY);
        }
        MatchGroupView resolved = null;
        if (proposal.resolvesMatchGroupId() != null) {
            resolved = store.lock(proposal.resolvesMatchGroupId())
                    .filter(g -> g.entityId().equals(entityId))
                    .orElseThrow(() -> DomainException.notFound("match_group", proposal.resolvesMatchGroupId()));
            if (resolved.state() != MatchGroupState.PROPOSED || !resolved.ambiguous()) {
                throw DomainException.conflict("match_group_not_ambiguous", "Only a PROPOSED ambiguous group can be "
                        + "resolved by a new proposal.");
            }
            Set<UUID> groupLines = new HashSet<>();
            resolved.items().stream().filter(i -> i.side() == MatchSide.BANK_LINE)
                    .forEach(i -> groupLines.add(i.bankLineId()));
            if (!groupLines.equals(new HashSet<>(ids))) {
                throw new DomainException("resolve_lines_mismatch", "A resolution proposes exactly the bank lines of "
                        + "the ambiguous group.", HttpStatus.UNPROCESSABLE_ENTITY);
            }
        }
        for (BankLineRow line : lines) {
            boolean free = line.state() == BankLineState.UNMATCHED
                    || (resolved != null && line.state() == BankLineState.PROPOSED
                            && resolved.id().equals(line.matchGroupId()));
            if (!free) {
                throw new DomainException("bank_line_not_unmatched", "Bank line " + line.lineNo() + " is "
                        + line.state() + "; only UNMATCHED lines can be proposed.", HttpStatus.CONFLICT,
                        Map.of("bankLineId", line.id(), "state", line.state().name()));
            }
        }
        MoneyAccountView account = accounts.find(accountId).orElseThrow();
        Sql.allocationLock(jdbc, entityId, currency);

        Set<String> identities = new LinkedHashSet<>();
        for (ManualProposal.Allocation a : proposal.allocations()) {
            if (!identities.add(a.accountKey() + "/" + a.openItemKey())) {
                throw new DomainException("duplicate_allocation", "Allocate each open item once: " + a.openItemKey(),
                        HttpStatus.UNPROCESSABLE_ENTITY);
            }
        }
        Map<String, CandidateLoader.OpenItem> items = loader.items(entityId, currency, identities, null);
        long amount = lines.stream().mapToLong(BankLineRow::amountMinor).sum();
        LocalDate valueDate = lines.stream().map(BankLineRow::valueDate).max(LocalDate::compareTo).orElseThrow();
        Tolerances tolerances = loader.tolerances(entityId);
        Long tolerance = null;
        boolean shortPaid = false;
        List<MatchGroupStore.Allocation> allocations = new ArrayList<>();
        List<Map<String, Object>> facts = new ArrayList<>();
        for (ManualProposal.Allocation a : proposal.allocations()) {
            CandidateLoader.OpenItem item = items.get(a.accountKey() + "/" + a.openItemKey());
            if (item == null || !item.open()) {
                throw new DomainException("open_item_not_found", "There is no open item " + a.openItemKey() + " on "
                        + a.accountKey() + ".", HttpStatus.NOT_FOUND, Map.of("openItemKey", a.openItemKey()));
            }
            if (!item.candidateAccount()) {
                throw new DomainException("open_item_not_matchable", "Open items of " + item.accountKey()
                        + " are not cleared by bank lines.", HttpStatus.UNPROCESSABLE_ENTITY);
            }
            if (!item.currency().equals(currency)) {
                throw new DomainException("currency_mismatch", "Open item " + a.openItemKey() + " is in "
                        + item.currency() + ", the bank lines in " + currency + ".", HttpStatus.UNPROCESSABLE_ENTITY);
            }
            requireAvailable(a.openItemKey(), a.amountMinor(), item.availableMinor());
            if (Math.abs(a.amountMinor()) < Math.abs(item.availableMinor())
                    && OpenItemKeys.REMIT.equals(OpenItemKeys.prefix(a.openItemKey()))) {
                shortPaid = true;
            }
            long partyTolerance = tolerances.tolerance(item.partyId(), valueDate, amount);
            tolerance = tolerance == null ? partyTolerance : Math.min(tolerance, partyTolerance);
            allocations.add(new MatchGroupStore.Allocation(item.accountKey(), item.itemKey(), item.id(),
                    item.partyId(), a.amountMinor()));
            Map<String, Object> fact = new LinkedHashMap<>();
            fact.put("openItemKey", item.itemKey());
            fact.put("availableMinor", item.availableMinor());
            fact.put("allocationMinor", a.amountMinor());
            facts.add(fact);
        }
        long toleranceMinor = tolerance == null ? 0 : tolerance;
        long allocated = allocations.stream().mapToLong(MatchGroupStore.Allocation::amountMinor).sum();
        long difference = amount - allocated;
        if (difference < 0 && -difference > toleranceMinor) {
            throw new DomainException("difference_beyond_tolerance", "The bank paid " + (-difference)
                    + " minor units less than allocated, beyond the tolerance of " + toleranceMinor
                    + "; allocate part of an item instead.", HttpStatus.UNPROCESSABLE_ENTITY,
                    Map.of("differenceMinor", difference, "toleranceMinor", toleranceMinor));
        }
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("manual", true);
        evidence.put("allocations", facts);
        evidence.put("flags", shortPaid ? List.of(FLAG_SHORT) : List.of());
        if (resolved != null) {
            evidence.put("resolvesMatchGroupId", resolved.id().toString());
        }
        Instant now = clock.instant();
        MatchGroupStore.NewGroup group = new MatchGroupStore.NewGroup(entityId, accountId, MatchActorKind.HUMAN,
                MatchStrategyKind.MANUAL, null, false, true, json.createArrayNode(), currency, toleranceMinor,
                valueDate, json.valueToTree(evidence), blankToNull(proposal.note()), makerId, now, lines,
                allocations);
        UUID id = store.insert(group, resolved == null ? null : resolved.id());
        supersedeSuggestions(ids);
        if (resolved != null) {
            jdbc.sql("""
                            update banking.match_group
                            set state = 'REJECTED', rejected_by = :maker, rejected_at = :now, rejection_reason = :reason,
                                claimed_by = null, claim_expires_at = null, version = version + 1
                            where id = :id
                            """)
                    .param("maker", makerId).param("now", Sql.ts(now)).param("reason", "resolved by " + id)
                    .param("id", resolved.id()).update();
            audit.recordForEntity(entityId, Actor.human(makerId), "match.resolved", "match_group",
                    resolved.id().toString(), "Resolved the ambiguous match by proposal " + id,
                    Map.of("resolvedBy", id.toString()));
            queueChanged(resolved.id());
        }
        ApprovalRef ref = approvals.openForReview(new OpenApproval(entityId, ApprovalSubjectTypes.MATCH, id, makerId,
                Money.of(Math.abs(amount), currency), describe(account, lines, MatchStrategyKind.MANUAL),
                approvalPayload(account, group, id)));
        jdbc.sql("update banking.match_group set approval_request_id = :r where id = :id and approval_request_id is null")
                .param("r", ref.requestId()).param("id", id).update();
        Map<String, Object> data = groupData(group, id);
        data.put("flags", shortPaid ? List.of(FLAG_SHORT) : List.of());
        audit.recordForEntity(entityId, Actor.human(makerId), "match.proposed", "match_group", id.toString(),
                "Proposed " + describe(account, lines, MatchStrategyKind.MANUAL), data);
        queueChanged(id);
        return store.find(id).orElseThrow();
    }

    /**
     * A valid suggestion as a PROPOSED group of actor AI (r3.md 5.5): the maker's path, so an ambiguous RULE group of the
     * line is resolved the same way, and always reviewed (a null amount never auto-approves). Answers a reason instead
     * of throwing when the line or an item changed meanwhile. The caller's transaction holds the line locks.
     */
    SuggestionPort.Proposed proposeSuggestion(SuggestionPort.Proposal p) {
        BankLineRow line = jdbc.sql("select " + BankLineRow.COLUMNS + """
                         from banking.bank_line l where l.id = :id and l.entity_id = :e for update
                        """)
                .param("id", p.lineId()).param("e", p.entityId()).query(BankLineRow::map).optional().orElse(null);
        MatchGroupView resolved = line == null || line.matchGroupId() == null ? null
                : store.lock(line.matchGroupId()).orElse(null);
        boolean leftover = line != null && (line.state() == BankLineState.UNMATCHED
                || (line.state() == BankLineState.PROPOSED && resolved != null && resolved.ambiguous()
                        && resolved.actorKind() == MatchActorKind.RULE
                        && resolved.items().stream().filter(i -> i.side() == MatchSide.BANK_LINE).count() == 1));
        if (!leftover) {
            return new SuggestionPort.Proposed(null, null, "line_changed");
        }
        Sql.allocationLock(jdbc, p.entityId(), line.currency());
        Map<String, CandidateLoader.OpenItem> items = loader.items(p.entityId(), line.currency(),
                p.items().stream().map(SuggestionPort.Item::identity).toList(), null);
        List<MatchGroupStore.Allocation> allocations = new ArrayList<>();
        for (SuggestionPort.Item expected : p.items()) {
            CandidateLoader.OpenItem item = items.get(expected.identity());
            if (item == null || !item.open() || item.availableMinor() != expected.availableMinor()) {
                return new SuggestionPort.Proposed(null, null, "item_changed");
            }
            allocations.add(new MatchGroupStore.Allocation(item.accountKey(), item.itemKey(), item.id(),
                    item.partyId(), item.availableMinor()));
        }
        MoneyAccountView account = accounts.find(line.moneyAccountId()).orElseThrow();
        long tolerance = loader.tolerances(p.entityId()).tolerance(p.items().getFirst().partyId(), line.valueDate(),
                line.amountMinor());
        Instant now = clock.instant();
        MatchGroupStore.NewGroup group = new MatchGroupStore.NewGroup(p.entityId(), account.id(), MatchActorKind.AI,
                MatchStrategyKind.AI_SUGGESTION, p.ruleVersion(), false, true, json.createArrayNode(), line.currency(),
                tolerance, line.valueDate(), json.valueToTree(p.evidence()), null, p.requestedBy(), now,
                List.of(line), allocations);
        UUID id = store.insert(group, resolved == null ? null : resolved.id());
        if (resolved != null) {
            takeBack(resolved, "superseded_by_ai_suggestion", now, Map.of("supersededBy", id.toString()));
        }
        String summary = describe(account, List.of(line), MatchStrategyKind.AI_SUGGESTION);
        ApprovalRef ref = approvals.openForReview(new OpenApproval(p.entityId(), ApprovalSubjectTypes.MATCH, id,
                p.requestedBy(), null, summary, approvalPayload(account, group, id)));
        jdbc.sql("update banking.match_group set approval_request_id = :r where id = :id and approval_request_id is null")
                .param("r", ref.requestId()).param("id", id).update();
        Map<String, Object> data = groupData(group, id);
        data.put("requestedBy", p.requestedBy().toString());
        data.put("correlationId", p.evidence().get("aiCorrelationId"));
        data.put("matchType", p.evidence().get("matchType"));
        audit.recordForEntity(p.entityId(), Actor.ai(), "match.proposed", "match_group", id.toString(),
                "Proposed " + summary, data);
        queueChanged(id);
        return new SuggestionPort.Proposed(id, line.state().name(), null);
    }

    /** The system rejects an ambiguous RULE group: nobody refused it, a better answer or newer data replaced it. */
    private void takeBack(MatchGroupView group, String reason, Instant now, Map<String, Object> data) {
        jdbc.sql("""
                        update banking.match_group
                        set state = 'REJECTED', rejected_by = null, rejected_at = :now, rejection_reason = :reason,
                            claimed_by = null, claim_expires_at = null, version = version + 1
                        where id = :id
                        """)
                .param("now", Sql.ts(now)).param("reason", reason).param("id", group.id()).update();
        Map<String, Object> facts = new LinkedHashMap<>(data);
        facts.put("reason", reason);
        audit.recordForEntity(group.entityId(), Actor.system(), "match.rejected", "match_group", group.id().toString(),
                "Took back the ambiguous match: " + reason, facts);
        queueChanged(group.id());
    }

    /** The latest suggestion of these lines no longer stands; its record stays readable. */
    private void supersedeSuggestions(List<UUID> lineIds) {
        jdbc.sql("""
                        update banking.bank_line
                        set ai_suggestion = jsonb_set(ai_suggestion, '{state}', '"SUPERSEDED"')
                        where id = any(cast(:ids as uuid[])) and ai_suggestion is not null
                          and ai_suggestion ->> 'state' <> 'SUPERSEDED'
                        """)
                .param("ids", Sql.uuidArray(lineIds)).update();
    }

    /**
     * Ambiguous groups of other lines that count on an item this group is about to clear (r3.md 5.5). The caller holds
     * the allocation lock; groups another transaction is resolving right now are skipped.
     */
    private List<UUID> ambiguousOver(MatchGroupView group) {
        List<String> keys = group.items().stream().filter(i -> i.side() == MatchSide.OPEN_ITEM)
                .map(i -> i.accountKey() + "/" + i.openItemKey()).toList();
        return jdbc.sql("""
                        select g.id from banking.match_group g
                        where g.entity_id = :e and g.id <> :id and g.state = 'PROPOSED' and g.ambiguous
                          and (exists (select 1 from banking.match_item mi
                                       where mi.match_group_id = g.id and mi.side = 'OPEN_ITEM'
                                         and mi.account_key || '/' || mi.open_item_key = any(cast(:keys as text[])))
                               or exists (select 1 from jsonb_array_elements(g.alternatives) a,
                                                 jsonb_array_elements(a -> 'openItems') i
                                          where i ->> 'accountKey' || '/' || (i ->> 'openItemKey')
                                                = any(cast(:keys as text[]))))
                        order by g.id
                        for update of g skip locked
                        """)
                .param("e", group.entityId()).param("id", group.id()).param("keys", Sql.textArray(keys))
                .query(UUID.class).list();
    }

    /** Frees the lines of those groups for a new engine pass, which now sees one solution less. */
    private void reevaluate(UUID entityId, UUID approvedGroupId, List<UUID> groupIds) {
        Instant now = clock.instant();
        for (UUID groupId : groupIds) {
            MatchGroupView group = store.find(groupId).orElseThrow();
            List<UUID> locked = jdbc.sql("""
                            select l.id from banking.bank_line l where l.match_group_id = :id order by l.id
                            for update skip locked
                            """)
                    .param("id", groupId).query(UUID.class).list();
            if (locked.size() != group.items().stream().filter(i -> i.side() == MatchSide.BANK_LINE).count()) {
                continue;
            }
            takeBack(group, "candidates_changed", now, Map.of("changedBy", approvedGroupId.toString()));
            supersedeSuggestions(locked);
            jdbc.sql("""
                            update banking.bank_line
                            set state = 'UNMATCHED', match_group_id = null, auto_match_at = null, version = version + 1
                            where match_group_id = :id and state = 'PROPOSED'
                            """)
                    .param("id", groupId).update();
            AutoMatchJob job = new AutoMatchJob(entityId, group.moneyAccountId());
            jobs.enqueueOnce(BankingJobs.AUTO_MATCH, job.dedupeKey(), job);
        }
    }

    private static void requireAvailable(String key, long allocation, long available) {
        if (allocation == 0 || available == 0 || Long.signum(allocation) != Long.signum(available)
                || Math.abs(allocation) > Math.abs(available)) {
            throw new DomainException("allocation_exceeds_open_amount", "The allocation " + allocation + " to " + key
                    + " exceeds what is still open on it (" + available + ").", HttpStatus.CONFLICT,
                    Map.of("openItemKey", key, "availableMinor", available, "allocationMinor", allocation));
        }
    }

    // --- the review queue -------------------------------------------------------------------------------------------

    @Override
    @Transactional
    public Optional<MatchGroupView> claimNext(UUID entityId, UUID checkerId, UUID moneyAccountId,
            MatchActorKind actorKind) {
        // One claim-next per checker and entity at a time: without it, two parallel calls of one checker both see "no
        // lease held" and each lease a different proposal (ConcurrencyIT, banking.md D29).
        Sql.advisoryLock(jdbc, "banking:claim-next:" + entityId + ":" + checkerId);
        Instant now = clock.instant();
        Optional<UUID> held = jdbc.sql("""
                        select g.id from banking.match_group g
                        where g.entity_id = :e and g.state = 'PROPOSED' and g.claimed_by = :checker
                          and g.claim_expires_at > :now
                          and (cast(:account as uuid) is null or g.money_account_id = :account)
                          and (cast(:actor as text) is null or g.actor_kind = :actor)
                        order by g.proposed_at, g.id
                        limit 1
                        """)
                .param("e", entityId).param("checker", checkerId).param("now", Sql.ts(now))
                .param("account", moneyAccountId).param("actor", actorKind == null ? null : actorKind.name())
                .query(UUID.class).optional();
        if (held.isPresent()) {
            return store.find(held.get());
        }
        Optional<UUID> claimed = jdbc.sql("""
                        update banking.match_group g
                        set claimed_by = :checker, claim_expires_at = :expires, version = g.version + 1
                        where g.id = (select q.id from banking.match_group q
                                      where q.entity_id = :e and q.state = 'PROPOSED' and not q.ambiguous
                                        and q.approval_request_id is not null
                                        and (q.claimed_by is null or q.claim_expires_at <= :now)
                                        and (q.proposed_by is null or q.proposed_by <> :checker)
                                        and (cast(:account as uuid) is null or q.money_account_id = :account)
                                        and (cast(:actor as text) is null or q.actor_kind = :actor)
                                      order by q.proposed_at, q.id
                                      for update skip locked
                                      limit 1)
                        returning g.id
                        """)
                .param("checker", checkerId)
                .param("expires", Sql.ts(now.plus(settings.claimLease())))
                .param("e", entityId)
                .param("now", Sql.ts(now))
                .param("account", moneyAccountId)
                .param("actor", actorKind == null ? null : actorKind.name())
                .query(UUID.class)
                .optional();
        claimed.ifPresent(id -> {
            audit.recordForEntity(entityId, Actor.human(checkerId), "match.claimed", "match_group", id.toString(),
                    "Claimed the match for review", Map.of("leaseSeconds", settings.claimLease().toSeconds()));
            queueChanged(id);
        });
        return claimed.flatMap(store::find);
    }

    @Override
    @Transactional
    public MatchGroupView claim(UUID matchGroupId, int expectedVersion, UUID checkerId) {
        MatchGroupView group = lockInScope(matchGroupId);
        if (group.version() != expectedVersion) {
            throw Problems.staleVersion(group.version());
        }
        if (group.state() != MatchGroupState.PROPOSED || group.approvalRequestId() == null) {
            throw notProposed(group);
        }
        if (group.ambiguous()) {
            throw DomainException.conflict("match_group_ambiguous", "An ambiguous match is resolved by a maker's "
                    + "proposal, not reviewed.");
        }
        if (checkerId.equals(group.proposedBy())) {
            throw segregation("You proposed this match, so someone else has to review it.");
        }
        Instant now = clock.instant();
        if (group.claimedBy() != null && !group.claimedBy().equals(checkerId) && group.claimExpiresAt().isAfter(now)) {
            throw new DomainException("lease_held", "Another checker is reviewing this match.", HttpStatus.CONFLICT,
                    Map.of("claimedBy", group.claimedBy(), "claimExpiresAt", group.claimExpiresAt().toString()));
        }
        jdbc.sql("""
                        update banking.match_group set claimed_by = :checker, claim_expires_at = :expires,
                            version = version + 1
                        where id = :id
                        """)
                .param("checker", checkerId).param("expires", Sql.ts(now.plus(settings.claimLease())))
                .param("id", matchGroupId).update();
        audit.recordForEntity(group.entityId(), Actor.human(checkerId), "match.claimed", "match_group",
                matchGroupId.toString(), "Claimed the match for review",
                Map.of("leaseSeconds", settings.claimLease().toSeconds()));
        queueChanged(matchGroupId);
        return store.find(matchGroupId).orElseThrow();
    }

    @Override
    @Transactional
    public MatchGroupView release(UUID matchGroupId, int expectedVersion, UUID checkerId) {
        MatchGroupView group = lockInScope(matchGroupId);
        if (group.version() != expectedVersion) {
            throw Problems.staleVersion(group.version());
        }
        if (group.state() != MatchGroupState.PROPOSED || !checkerId.equals(group.claimedBy())) {
            throw DomainException.conflict("lease_not_held", "You do not hold the review lease of this match.");
        }
        jdbc.sql("""
                        update banking.match_group set claimed_by = null, claim_expires_at = null, version = version + 1
                        where id = :id
                        """)
                .param("id", matchGroupId).update();
        audit.recordForEntity(group.entityId(), Actor.human(checkerId), "match.released", "match_group",
                matchGroupId.toString(), "Released the match back to the queue", Map.of());
        queueChanged(matchGroupId);
        return store.find(matchGroupId).orElseThrow();
    }

    @Override
    @Transactional
    public MatchGroupView reverse(UUID matchGroupId, int expectedVersion, UUID userId, String reason) {
        MatchGroupView group = lockInScope(matchGroupId);
        if (group.version() != expectedVersion) {
            throw Problems.staleVersion(group.version());
        }
        if (group.state() != MatchGroupState.APPROVED) {
            throw DomainException.conflict("match_not_approved", "Only an APPROVED match can be reversed; this one is "
                    + group.state() + ".");
        }
        List<BankLineRow> lines = store.lines(matchGroupId);
        if (lines.stream().anyMatch(l -> l.state() == BankLineState.RECONCILED)) {
            throw DomainException.conflict("bank_line_reconciled", "A line of this match is reconciled in a closed "
                    + "period.");
        }
        boolean posted = jdbc.sql("""
                        select count(*) from ledger.v_business_event
                        where event_key = :key and status = 'POSTED'
                        """)
                .param("key", BankingEvents.bankLineMatchedKey(matchGroupId)).query(Long.class).single() > 0;
        if (!posted) {
            throw DomainException.conflict("match_not_posted_yet", "The journal of this match is not posted yet; "
                    + "try again in a moment.");
        }
        String text = reason == null || reason.isBlank() ? "reversed" : reason.strip();
        Instant now = clock.instant();
        jdbc.sql("""
                        update banking.match_group
                        set state = 'REVERSED', reversed_by = :user, reversed_at = :now, reversal_reason = :reason,
                            version = version + 1
                        where id = :id
                        """)
                .param("user", userId).param("now", Sql.ts(now)).param("reason", text).param("id", matchGroupId)
                .update();
        supersedeSuggestions(lines.stream().map(BankLineRow::id).toList());
        jdbc.sql("""
                        update banking.bank_line
                        set state = 'UNMATCHED', match_group_id = null, auto_match_at = :now, version = version + 1
                        where match_group_id = :id and state = 'MATCHED'
                        """)
                .param("now", Sql.ts(now)).param("id", matchGroupId).update();
        events.submit(new BusinessEventDraft(group.entityId(), BankingEvents.BANK_MATCH_REVERSED,
                BankingEvents.bankMatchReversedKey(matchGroupId), clock.today(), BankingEvents.SOURCE_MODULE,
                BankingEvents.SOURCE_MATCH_GROUP, matchGroupId, new BankMatchReversed(matchGroupId)));
        payablesFollowUp(group, false);
        for (MatchItemView item : group.items()) {
            if (item.side() == MatchSide.OPEN_ITEM && item.openItemKey().startsWith("PAYOUT:")) {
                transitions.unbanked(group.entityId(), item.openItemKey().substring("PAYOUT:".length()),
                        "match " + matchGroupId + " reversed");
            }
            if (item.side() == MatchSide.OPEN_ITEM && OpenItemKeys.REMIT.equals(OpenItemKeys.prefix(item.openItemKey()))) {
                transitions.unbanked(group.entityId(), item.openItemKey().substring(OpenItemKeys.REMIT.length() + 1),
                        "match " + matchGroupId + " reversed");
            }
        }
        audit.recordForEntity(group.entityId(), Actor.human(userId), "match.reversed", "match_group",
                matchGroupId.toString(), "Reversed the match: " + text,
                Map.of("reason", text, "amountMinor", group.amountMinor()));
        queueChanged(matchGroupId);
        return store.find(matchGroupId).orElseThrow();
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<MatchGroupView> find(UUID matchGroupId) {
        return store.find(matchGroupId);
    }

    // --- decisions (MatchApprovalHandler) ---------------------------------------------------------------------------

    /** The lease and segregation-of-duties checks before a checker's decision (docs/spec/banking.md 8). */
    void beforeDecision(ApprovalRequestView request, UUID deciderId, ApprovalDecision decision) {
        MatchGroupView group = store.lock(request.subjectId())
                .orElseThrow(() -> DomainException.notFound("match_group", request.subjectId()));
        if (group.state() != MatchGroupState.PROPOSED || group.ambiguous()) {
            throw notProposed(group);
        }
        if (deciderId.equals(group.proposedBy())) {
            throw segregation("You proposed this match, so someone else has to decide it.");
        }
        if (!deciderId.equals(group.claimedBy())) {
            throw DomainException.conflict("lease_not_held", "Claim the match from the review queue before deciding "
                    + "it.");
        }
        if (!group.claimExpiresAt().isAfter(clock.instant())) {
            throw DomainException.conflict("lease_expired", "Your review lease expired; claim the match again.");
        }
        if (decision == ApprovalDecision.APPROVE) {
            checkAvailability(group);
        }
    }

    private void checkAvailability(MatchGroupView group) {
        Sql.allocationLock(jdbc, group.entityId(), group.currency());
        Set<String> identities = new LinkedHashSet<>();
        group.items().stream().filter(i -> i.side() == MatchSide.OPEN_ITEM)
                .forEach(i -> identities.add(i.accountKey() + "/" + i.openItemKey()));
        Map<String, CandidateLoader.OpenItem> items = loader.items(group.entityId(), group.currency(), identities,
                group.id());
        for (MatchItemView item : group.items()) {
            if (item.side() != MatchSide.OPEN_ITEM) {
                continue;
            }
            CandidateLoader.OpenItem open = items.get(item.accountKey() + "/" + item.openItemKey());
            requireAvailable(item.openItemKey(), item.amountMinor(), open == null || !open.open() ? 0
                    : open.availableMinor());
        }
    }

    /** The group's approval: lines MATCHED, BankLineMatched submitted, follow-ups raised. */
    void approved(ApprovalRequestView request, UUID approverId) {
        MatchGroupView group = store.lock(request.subjectId())
                .orElseThrow(() -> DomainException.notFound("match_group", request.subjectId()));
        if (group.state() == MatchGroupState.APPROVED) {
            return;
        }
        if (group.state() != MatchGroupState.PROPOSED || group.ambiguous()) {
            throw notProposed(group);
        }
        boolean auto = request.requiredLevels() == 0;
        UUID approvedBy = auto ? null : approverId;
        if (approvedBy != null && approvedBy.equals(group.proposedBy())) {
            throw segregation("You proposed this match, so someone else has to approve it.");
        }
        if (!auto) {
            checkAvailability(group);
        }
        List<UUID> stale = auto ? List.of() : ambiguousOver(group);
        Instant now = clock.instant();
        jdbc.sql("""
                        update banking.match_group
                        set state = 'APPROVED', approved_by = :by, approved_at = :now,
                            approval_request_id = coalesce(approval_request_id, :request),
                            claimed_by = null, claim_expires_at = null, version = version + 1
                        where id = :id
                        """)
                .param("by", approvedBy).param("now", Sql.ts(now)).param("request", request.id())
                .param("id", group.id()).update();
        jdbc.sql("""
                        update banking.bank_line set state = 'MATCHED', version = version + 1
                        where match_group_id = :id and state = 'PROPOSED'
                        """)
                .param("id", group.id()).update();
        MoneyAccountView account = accounts.find(group.moneyAccountId()).orElseThrow();
        List<BankLineMatched.Allocation> allocations = group.items().stream()
                .filter(i -> i.side() == MatchSide.OPEN_ITEM)
                .map(i -> new BankLineMatched.Allocation(i.openItemKey(), i.accountKey(), i.amountMinor()))
                .toList();
        events.submit(new BusinessEventDraft(group.entityId(), BankingEvents.BANK_LINE_MATCHED,
                BankingEvents.bankLineMatchedKey(group.id()), group.valueDate(), BankingEvents.SOURCE_MODULE,
                BankingEvents.SOURCE_MATCH_GROUP, group.id(), new BankLineMatched(group.id(), account.id(),
                        account.ledgerAccountId(), group.valueDate(), group.amountMinor(), group.currency(),
                        allocations, group.differenceMinor(), group.differenceAccountKey())));
        followUps(group);
        payablesFollowUp(group, true);
        reevaluate(group.entityId(), group.id(), stale);
        List<BankLineRow> lines = store.lines(group.id());
        transitions.postedIfDone(lines.stream().map(BankLineRow::statementId).toList());
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("approvalRequestId", request.id().toString());
        data.put("strategy", group.strategy().name());
        data.put("amountMinor", group.amountMinor());
        data.put("differenceMinor", group.differenceMinor());
        if (auto) {
            audit.recordForEntity(group.entityId(), Actor.rule(), "match.auto_approved", "match_group",
                    group.id().toString(), "Auto-approved below the MATCH ceiling: "
                            + describe(account, lines, group.strategy()), data);
        } else {
            audit.recordForEntity(group.entityId(), Actor.human(approverId), "match.approved", "match_group",
                    group.id().toString(), "Approved " + describe(account, lines, group.strategy()), data);
        }
        queueChanged(group.id());
    }

    /** SHORT_REMITTANCE drafts for flagged short payments; BANKED for remittance items the match cleared. */
    private void followUps(MatchGroupView group) {
        boolean shortFlag = false;
        JsonNode flags = group.evidence() == null ? null : group.evidence().get("flags");
        if (flags != null && flags.isArray()) {
            for (JsonNode flag : flags) {
                shortFlag |= FLAG_SHORT.equals(flag.asString());
            }
        }
        Set<String> identities = new LinkedHashSet<>();
        group.items().stream().filter(i -> i.side() == MatchSide.OPEN_ITEM)
                .forEach(i -> identities.add(i.accountKey() + "/" + i.openItemKey()));
        // availability with every reservation, this group's included: what is left once its journal posts
        Map<String, CandidateLoader.OpenItem> items = loader.items(group.entityId(), group.currency(), identities, null);
        List<ExceptionDraft> drafts = new ArrayList<>();
        for (MatchItemView item : group.items()) {
            if (item.side() == MatchSide.OPEN_ITEM && item.openItemKey().startsWith("PAYOUT:")) {
                CandidateLoader.OpenItem payout = items.get(item.accountKey() + "/" + item.openItemKey());
                if (payout == null || payout.availableMinor() == 0) {
                    // R2c 7.4: the payout ref is the statement ref, so PAYOUT:{providerCode}:{ref} names the statement
                    transitions.banked(group.entityId(), item.openItemKey().substring("PAYOUT:".length()),
                            "payout " + item.openItemKey() + " cleared by match " + group.id());
                }
                continue;
            }
            if (item.side() != MatchSide.OPEN_ITEM
                    || !OpenItemKeys.REMIT.equals(OpenItemKeys.prefix(item.openItemKey()))) {
                continue;
            }
            CandidateLoader.OpenItem open = items.get(item.accountKey() + "/" + item.openItemKey());
            long left = open == null ? 0 : open.availableMinor();
            String statementKey = item.openItemKey().substring(OpenItemKeys.REMIT.length() + 1);
            if (left == 0) {
                transitions.banked(group.entityId(), statementKey, "remittance " + item.openItemKey()
                        + " cleared by match " + group.id());
            } else if (shortFlag && Long.signum(left) == Long.signum(item.amountMinor()) && open.partyId() != null) {
                ObjectNode evidence = json.createObjectNode();
                evidence.put("matchGroupId", group.id().toString());
                evidence.put("openItemKey", item.openItemKey());
                evidence.put("paidMinor", item.amountMinor());
                evidence.put("expectedMinor", item.amountMinor() + left);
                evidence.put("shortMinor", Math.abs(left));
                evidence.put("summaryEn", "The bank credit paid " + item.amountMinor() + " of "
                        + (item.amountMinor() + left) + " for " + statementKey + ".");
                drafts.add(new ExceptionDraft(group.entityId(), ExceptionType.SHORT_REMITTANCE,
                        "SHORT_REMITTANCE:" + item.openItemKey(), open.partyId(), null, null, null, List.of(),
                        Math.abs(left), group.currency(), group.valueDate(), evidence));
            }
        }
        if (!drafts.isEmpty()) {
            jobs.enqueue(DisputesJobs.RAISE_EXCEPTIONS, new RaiseExceptions(drafts));
        }
    }

    /** R2a: payables hears about matched or unmatched payables items (job payables.payments-matched / -unmatched). */
    private void payablesFollowUp(MatchGroupView group, boolean matched) {
        List<ItemsMatched.Item> items = group.items().stream()
                .filter(i -> i.side() == MatchSide.OPEN_ITEM)
                .filter(i -> CandidateLoader.PAYABLES_PREFIXES.stream().anyMatch(p -> i.openItemKey().startsWith(p)))
                .map(i -> new ItemsMatched.Item(i.openItemKey(), group.currency(), i.amountMinor()))
                .toList();
        if (items.isEmpty()) {
            return;
        }
        if (matched) {
            jobs.enqueue("payables.payments-matched", new ItemsMatched(group.entityId(), group.id(),
                    group.moneyAccountId(), group.valueDate(), items));
        } else {
            jobs.enqueue("payables.payments-unmatched", new ItemsUnmatched(group.entityId(), group.id(), items));
        }
    }

    /** The group's rejection: lines back to UNMATCHED (stamped, so the engine does not propose them at once). */
    void rejected(ApprovalRequestView request, UUID deciderId, String reason) {
        MatchGroupView group = store.lock(request.subjectId())
                .orElseThrow(() -> DomainException.notFound("match_group", request.subjectId()));
        if (group.state() == MatchGroupState.REJECTED) {
            return;
        }
        if (group.state() != MatchGroupState.PROPOSED) {
            throw notProposed(group);
        }
        Instant now = clock.instant();
        String text = reason == null || reason.isBlank() ? "rejected" : reason.strip();
        jdbc.sql("""
                        update banking.match_group
                        set state = 'REJECTED', rejected_by = :by, rejected_at = :now, rejection_reason = :reason,
                            claimed_by = null, claim_expires_at = null, version = version + 1
                        where id = :id
                        """)
                .param("by", deciderId).param("now", Sql.ts(now)).param("reason", text).param("id", group.id())
                .update();
        supersedeSuggestions(store.lines(group.id()).stream().map(BankLineRow::id).toList());
        jdbc.sql("""
                        update banking.bank_line
                        set state = 'UNMATCHED', match_group_id = null, auto_match_at = :now, version = version + 1
                        where match_group_id = :id and state = 'PROPOSED'
                        """)
                .param("now", Sql.ts(now)).param("id", group.id()).update();
        audit.recordForEntity(group.entityId(), deciderId == null ? Actor.system() : Actor.human(deciderId),
                "match.rejected", "match_group", group.id().toString(), "Rejected the match: " + text,
                Map.of("reason", text));
        queueChanged(group.id());
    }

    // --- helpers ----------------------------------------------------------------------------------------------------

    private MatchGroupView lockInScope(UUID id) {
        return store.lock(id).orElseThrow(() -> DomainException.notFound("match_group", id));
    }

    private static DomainException notProposed(MatchGroupView group) {
        return new DomainException("match_group_not_proposed", "This match is " + group.state()
                + (group.ambiguous() ? " and ambiguous" : "") + "; only a PROPOSED match in review can be decided.",
                HttpStatus.CONFLICT, Map.of("state", group.state().name()));
    }

    private static DomainException segregation(String message) {
        return new DomainException("segregation_of_duties", message, HttpStatus.CONFLICT,
                Map.of("rule", "match_self_approval"));
    }

    private void queueChanged(UUID groupId) {
        store.find(groupId).ifPresent(g -> hub.publish(MatchingTopic.NAME, MatchingTopic.QUEUE_CHANGED,
                new MatchingTopic.QueueChanged(g.id(), g.moneyAccountId(), g.state(), g.claimedBy(),
                        g.claimExpiresAt(), g.version())));
    }

    private static Map<String, Object> groupData(MatchGroupStore.NewGroup group, UUID id) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("matchGroupId", id.toString());
        data.put("actor", group.actorKind().name());
        data.put("strategy", group.strategy().name());
        data.put("signature", group.signature());
        data.put("amountMinor", group.amountMinor());
        data.put("allocatedMinor", group.allocatedMinor());
        data.put("bankLineIds", group.lines().stream().map(l -> l.id().toString()).toList());
        data.put("openItemKeys", group.allocations().stream().map(MatchGroupStore.Allocation::openItemKey).toList());
        return data;
    }

    private JsonNode approvalPayload(MoneyAccountView account, MatchGroupStore.NewGroup group, UUID id) {
        ObjectNode payload = json.createObjectNode();
        payload.put("matchGroupId", id.toString());
        payload.put("moneyAccountId", account.id().toString());
        payload.put("moneyAccountCode", account.code());
        payload.put("actorKind", group.actorKind().name());
        payload.put("strategy", group.strategy().name());
        payload.put("amountMinor", group.amountMinor());
        payload.put("allocatedMinor", group.allocatedMinor());
        payload.put("differenceMinor", group.amountMinor() - group.allocatedMinor());
        payload.put("currency", group.currency());
        ArrayNode lines = payload.putArray("bankLines");
        for (BankLineRow line : group.lines()) {
            lines.addObject().put("bankLineId", line.id().toString()).put("lineNo", line.lineNo())
                    .put("valueDate", line.valueDate().toString()).put("amountMinor", line.amountMinor())
                    .put("narration", line.narration());
        }
        ArrayNode allocations = payload.putArray("allocations");
        for (MatchGroupStore.Allocation a : group.allocations()) {
            allocations.addObject().put("accountKey", a.accountKey()).put("openItemKey", a.openItemKey())
                    .put("amountMinor", a.amountMinor());
        }
        return payload;
    }

    static String describe(MoneyAccountView account, List<BankLineRow> lines, MatchStrategyKind strategy) {
        long amount = lines.stream().mapToLong(BankLineRow::amountMinor).sum();
        String which = lines.size() == 1 ? "line " + lines.getFirst().lineNo() : lines.size() + " lines";
        return "match of " + account.code() + " " + which + " (" + Money.of(amount, account.currency()) + ", "
                + strategy + ")";
    }

    private static String blankToNull(String text) {
        return text == null || text.isBlank() ? null : text.strip();
    }

    /** For the read side: line ids of a group by id. */
    Map<UUID, List<BankLineRow>> linesOf(List<UUID> groupIds) {
        Map<UUID, List<BankLineRow>> byGroup = new HashMap<>();
        for (UUID id : groupIds) {
            byGroup.put(id, store.lines(id));
        }
        return byGroup;
    }
}
