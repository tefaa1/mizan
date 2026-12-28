package app.mizan.banking.ai;

import app.mizan.ai.AiCallContext;
import app.mizan.ai.AiCallMeta;
import app.mizan.ai.AiCalls;
import app.mizan.ai.AiAvailability;
import app.mizan.ai.AiEffort;
import app.mizan.ai.AiGateway;
import app.mizan.ai.AiGuard;
import app.mizan.ai.AiOutcome;
import app.mizan.ai.AiPrompt;
import app.mizan.ai.AiProvenance;
import app.mizan.ai.AiRequest;
import app.mizan.ai.AiResult;
import app.mizan.ai.AiTraceKind;
import app.mizan.ai.AiUseCase;
import app.mizan.ai.ConditionalOnAiEnabled;
import app.mizan.ai.TraceSink;
import app.mizan.banking.BankLineAiSuggestion;
import app.mizan.banking.BankLineAiSuggestion.State;
import app.mizan.banking.BankingJobs;
import app.mizan.banking.ai.MatchSuggestions.EvidenceSource;
import app.mizan.banking.ai.SuggestionValidators.Verdict;
import app.mizan.banking.internal.SuggestionPort;
import app.mizan.banking.internal.SuggestionPort.Item;
import app.mizan.banking.internal.SuggestionPort.Line;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.jobs.JobQueue;
import app.mizan.platform.tenancy.TenantContext;
import app.mizan.platform.text.ArabicText;
import app.mizan.platform.web.DomainException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Feature B (r3.md 5): one structured call proposes matches for a batch of leftovers, the validators decide, and a valid
 * suggestion becomes a PROPOSED match group a person must approve. Whatever fails, the lines stay where they were and
 * the manual candidate finder keeps working.
 */
@Service
@ConditionalOnAiEnabled
public class MatchSuggestionService {

    /** Payload of {@link BankingJobs#SUGGEST_MATCHES}. */
    public record Job(UUID entityId, UUID correlationId, List<UUID> bankLineIds, UUID requestedBy) {
    }

    private static final String SUBJECT = "BANK_LINE_BATCH";

    private final AiGateway gateway;
    private final AiGuard guard;
    private final AiCalls calls;
    private final TraceSink trace;
    private final SuggestionPort port;
    private final JobQueue jobs;
    private final AiEffort effort;
    private final int maxTokens;
    private final int batchMax;
    private final Leftovers.Limits limits;

    MatchSuggestionService(AiGateway gateway, AiGuard guard, AiCalls calls, TraceSink trace, SuggestionPort port,
            JobQueue jobs,
            @Value("${app.ai.features.match-suggest.effort:medium}") String effort,
            @Value("${app.ai.features.match-suggest.max-tokens:16000}") int maxTokens,
            @Value("${app.ai.features.match-suggest.batch-max:25}") int batchMax,
            @Value("${app.ai.features.match-suggest.candidates-per-line:12}") int perLine,
            @Value("${app.ai.features.match-suggest.candidates-hard-cap:16}") int hardCap) {
        this.gateway = gateway;
        this.guard = guard;
        this.calls = calls;
        this.trace = trace;
        this.port = port;
        this.jobs = jobs;
        this.effort = AiEffort.valueOf(effort.toUpperCase(Locale.ROOT));
        this.maxTokens = maxTokens;
        this.batchMax = batchMax;
        this.limits = new Leftovers.Limits(perLine, hardCap);
    }

    /** Queues a run and returns its correlation id. One run per entity at a time. */
    @Transactional
    public UUID submit(UUID entityId, List<UUID> bankLineIds, UUID requestedBy) {
        guard.requireAvailable(AiUseCase.MATCH_SUGGEST);
        List<UUID> ids = bankLineIds.stream().distinct().toList();
        if (ids.size() > batchMax) {
            throw DomainException.badRequest("too_many_lines", "Select at most " + batchMax + " bank lines.");
        }
        Set<UUID> known = new HashSet<>(port.known(entityId, ids));
        ids.stream().filter(id -> !known.contains(id)).findFirst().ifPresent(id -> {
            throw DomainException.notFound("bank_line", id);
        });
        Set<UUID> leftovers = new HashSet<>();
        port.leftovers(entityId, ids).forEach(l -> leftovers.add(l.id()));
        List<UUID> settled = ids.stream().filter(id -> !leftovers.contains(id)).toList();
        if (!settled.isEmpty()) {
            throw new DomainException("not_a_leftover", "Only unmatched lines and lines of an ambiguous match can get "
                    + "suggestions.", HttpStatus.CONFLICT, Map.of("bankLineIds", settled));
        }
        UUID correlationId = Ids.newId();
        if (jobs.enqueueOnce(BankingJobs.SUGGEST_MATCHES, entityId.toString(),
                new Job(entityId, correlationId, ids, requestedBy)).isEmpty()) {
            throw DomainException.conflict("suggestion_in_progress", "Suggestions are already being prepared for this "
                    + "entity; try again in a moment.");
        }
        return correlationId;
    }

    /** The lease of a run's job: its one call, and time for the rest. */
    Duration lease() {
        return guard.longestCall().plusMinutes(5);
    }

    /** One run, in the job's transaction (tenant and entities bound). */
    void run(Job job) {
        UUID run = job.correlationId();
        List<Line> lines = port.leftovers(job.entityId(), job.bankLineIds());
        if (lines.isEmpty()) {
            trace.emit(run, AiTraceKind.FALLBACK_PATH, "SYSTEM", Map.of("reason", "no_leftovers"));
            return;
        }
        Leftovers batch = Leftovers.of(lines, port.universe(job.entityId(), lines.getFirst().currency()), limits);
        if (trace.turnStarted(run)) {
            // delivered again: the first attempt asked the model and was lost, so it is not asked (and paid) twice
            trace.emit(run, AiTraceKind.FALLBACK_PATH, "SYSTEM", Map.of("reason", "interrupted"));
            fallback(job, batch, null, "interrupted");
            return;
        }
        Map<String, Object> perLine = new LinkedHashMap<>();
        batch.lines().forEach(l -> perLine.put(l.handle(), batch.membership(l)));
        trace.emit(run, AiTraceKind.INPUT_RECEIVED, "HUMAN", Map.of("subjectType", SUBJECT, "leftovers",
                batch.lines().size(), "requestedBy", job.requestedBy().toString()));
        trace.emit(run, AiTraceKind.TOOL_RESULT, "RULE", Map.of("name", "candidate_finder", "summary",
                batch.candidates().size() + " candidates for " + batch.lines().size() + " leftovers", "candidateIds",
                perLine));

        AiAvailability available = guard.availability(AiUseCase.MATCH_SUGGEST);
        if (!available.available()) {
            trace.emit(run, AiTraceKind.FALLBACK_PATH, "SYSTEM", Map.of("reason", available.reason()));
            fallback(job, batch, null, available.reason());
            return;
        }
        AiPrompt prompt = MatchSuggestPrompt.build(batch);
        AiResult<MatchSuggestions> result = gateway.call(new AiRequest<>(new AiCallContext(TenantContext.require(),
                job.entityId(), AiUseCase.MATCH_SUGGEST, MatchSuggestPrompt.scenarioKey(prompt),
                MatchSuggestPrompt.VERSION, run, 1, job.requestedBy(), SUBJECT, null), prompt, MatchSuggestions.class,
                effort, maxTokens, () -> OfflineBaseline.answer(batch)));
        AiCallMeta meta = result.meta();
        if (meta.outcome() != AiOutcome.OK || result.value() == null) {
            fallback(job, batch, meta, meta.detail() == null ? meta.outcome().name().toLowerCase(Locale.ROOT)
                    : meta.detail());
            return;
        }
        decide(job, batch, meta, SuggestionValidators.check(result.value(), batch));
    }

    private void decide(Job job, Leftovers batch, AiCallMeta meta, SuggestionValidators.Result result) {
        UUID run = job.correlationId();
        for (String handle : result.unknownLines()) {
            trace.emit(run, AiTraceKind.REJECTED, "RULE", Map.of("subject", handle, "validator",
                    SuggestionValidators.KNOWN_HANDLES, "reason", "unknown_line", "params", Map.of()));
        }
        port.lock(job.entityId(), batch.lines().stream().map(l -> l.line().id()).toList());
        int accepted = 0;
        String firstReason = result.unknownLines().isEmpty() ? null : "unknown_line";
        for (Verdict verdict : result.verdicts()) {
            Verdict decided = verdict;
            BankLineAiSuggestion suggestion = suggestion(job, meta, decided);
            if (decided.state() == State.VALID) {
                SuggestionPort.Proposed proposed = port.propose(new SuggestionPort.Proposal(job.entityId(),
                        decided.leftover().line().id(), decided.items(), ruleVersion(meta), evidence(suggestion),
                        job.requestedBy()));
                if (proposed.reason() == null) {
                    accepted++;
                    suggestion = suggestion.withGroup(proposed.matchGroupId());
                    trace.emit(run, AiTraceKind.VALIDATOR, "RULE", Map.of("name", SuggestionValidators.WRITE_RECHECK,
                            "passed", true, "subject", decided.leftover().handle(), "detail", "all checks passed"));
                    trace.emit(run, AiTraceKind.STATE_TRANSITION, "RULE", Map.of("subjectType", "BANK_LINE",
                            "subjectId", decided.leftover().line().id().toString(), "from", proposed.fromState(), "to",
                            "PROPOSED", "matchGroupId", proposed.matchGroupId().toString()));
                } else {
                    decided = decided.rejected(SuggestionValidators.WRITE_RECHECK, proposed.reason(), Map.of());
                    suggestion = suggestion.rejected(decided.validator(), decided.reason(), decided.params());
                }
            }
            if (decided.state() == State.REJECTED) {
                firstReason = firstReason == null ? decided.reason() : firstReason;
                traceRejection(run, decided);
            }
            if ("line_changed".equals(decided.reason())) {
                continue; // somebody else decided the line meanwhile; their result stands
            }
            port.write(job.entityId(), decided.leftover().line().id(), suggestion);
        }
        int proposals = result.proposals();
        calls.recordVerdict(meta.callId(), proposals > 0 && accepted == 0 ? AiOutcome.REJECTED_BY_VALIDATOR
                : AiOutcome.OK, proposals, accepted, firstReason);
        port.changed(run, job.bankLineIds());
    }

    private void traceRejection(UUID run, Verdict v) {
        trace.emit(run, AiTraceKind.VALIDATOR, "RULE", Map.of("name", v.validator(), "passed", false, "subject",
                v.leftover().handle(), "detail", v.reason()));
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("subject", v.leftover().handle());
        payload.put("validator", v.validator());
        payload.put("reason", v.reason());
        payload.put("params", v.params());
        v.answer().evidence().stream().filter(e -> e.source() == EvidenceSource.NARRATION).findFirst()
                .ifPresent(e -> payload.put("offendingValue", e.quote()));
        trace.emit(run, AiTraceKind.REJECTED, "RULE", payload);
    }

    private void fallback(Job job, Leftovers batch, AiCallMeta meta, String reason) {
        port.lock(job.entityId(), batch.lines().stream().map(l -> l.line().id()).toList());
        Set<UUID> still = new HashSet<>();
        port.leftovers(job.entityId(), job.bankLineIds()).forEach(l -> still.add(l.id()));
        for (Leftovers.Leftover l : batch.lines()) {
            if (still.contains(l.line().id())) {
                port.write(job.entityId(), l.line().id(), new BankLineAiSuggestion(job.correlationId(),
                        meta == null ? null : meta.callId(), null, null, l.handle(), State.FALLBACK, "NONE", null, null,
                        null, null, reason, null, null, job.requestedBy(), port.now()));
            }
        }
        port.changed(job.correlationId(), job.bankLineIds());
    }

    // --- rendering: Java's numbers and the verified quotes ------------------------------------------------------------

    private BankLineAiSuggestion suggestion(Job job, AiCallMeta meta, Verdict v) {
        Line line = v.leftover().line();
        List<BankLineAiSuggestion.Quote> quotes = new ArrayList<>();
        BankLineAiSuggestion.Explanation explanation = null;
        if (v.suggested()) {
            for (MatchSuggestions.Evidence e : v.answer().evidence()) {
                String quote = ArabicText.canonicalize(e.quote());
                int start = e.source() == EvidenceSource.NARRATION ? line.narration().indexOf(quote) : -1;
                String ref = v.items().stream().filter(i -> e.source() != EvidenceSource.NARRATION
                        ? quote.equals(i.statementRef()) || Leftovers.providerNames(i).contains(quote)
                        : BatchNaming.names(quote, line.valueDate(), i)).map(Item::statementRef).findFirst()
                        .orElse(null);
                quotes.add(new BankLineAiSuggestion.Quote(e.source().name(), quote, start,
                        start < 0 ? -1 : start + quote.length(), ref));
            }
            List<BankLineAiSuggestion.Item> items = new ArrayList<>();
            for (Item i : v.items()) {
                items.add(new BankLineAiSuggestion.Item(i.statementRef(), i.periodStart(), i.periodEnd(),
                        i.availableMinor(), quotes.stream().filter(q -> i.statementRef().equals(q.candidateRef()))
                                .map(BankLineAiSuggestion.Quote::quote).findFirst()
                                .orElse(quotes.isEmpty() ? null : quotes.getFirst().quote())));
            }
            explanation = new BankLineAiSuggestion.Explanation(v.matchType().name(), items, line.amountMinor(),
                    line.amountMinor() - v.items().stream().mapToLong(Item::availableMinor).sum(), v.toleranceMinor(),
                    line.currency());
        }
        return new BankLineAiSuggestion(job.correlationId(), meta.callId(),
                meta.provenance() == null ? null : meta.provenance().name().toLowerCase(Locale.ROOT), meta.badge(),
                v.leftover().handle(), v.state(), v.matchType().name(), v.items().stream().map(i ->
                        new BankLineAiSuggestion.Allocation(i.accountKey(), i.itemKey(), i.statementRef())).toList(),
                quotes, explanation, v.validator(), v.reason(), v.params(), null, job.requestedBy(), port.now());
    }

    private static Map<String, Object> evidence(BankLineAiSuggestion s) {
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("aiCorrelationId", s.correlationId().toString());
        evidence.put("matchType", s.matchType());
        evidence.put("quotes", s.evidence());
        evidence.put("explanation", s.explanation());
        evidence.put("provenance", s.provenance());
        evidence.put("badge", s.badge());
        evidence.put("flags", List.of());
        return evidence;
    }

    private static String ruleVersion(AiCallMeta meta) {
        if (meta.provenance() == AiProvenance.AUTHORED) {
            return "authored-fixture";
        }
        return meta.provenance() == AiProvenance.BASELINE || meta.answeredModel() == null ? "offline-baseline"
                : meta.answeredModel();
    }
}
