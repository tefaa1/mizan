package app.mizan.banking.internal;

import app.mizan.banking.BankLineAiSuggestion;
import app.mizan.banking.BankLineState;
import app.mizan.banking.BankRuleState;
import app.mizan.banking.BankRuleView;
import app.mizan.banking.MatchActorKind;
import app.mizan.banking.MatchGroupState;
import app.mizan.banking.MatchGroupView;
import app.mizan.banking.MatchItemView;
import app.mizan.banking.MatchSide;
import app.mizan.banking.MoneyAccountDetails;
import app.mizan.banking.MoneyAccountState;
import app.mizan.banking.MoneyAccountView;
import app.mizan.banking.matching.CandidateItem;
import app.mizan.banking.matching.CandidatePool;
import app.mizan.banking.matching.MatchEngine;
import app.mizan.banking.matching.Solution;
import app.mizan.banking.web.BankLineAiSuggestionDto;
import app.mizan.banking.web.BankLineDto;
import app.mizan.banking.web.BankRuleDto;
import app.mizan.banking.web.MatchAllocationDto;
import app.mizan.banking.web.MatchAlternativeDto;
import app.mizan.banking.web.MatchBankLineDto;
import app.mizan.banking.web.MatchCandidateDto;
import app.mizan.banking.web.MatchCandidatesResponse;
import app.mizan.banking.web.MatchGroupActionsDto;
import app.mizan.banking.web.MatchGroupDto;
import app.mizan.banking.web.MatchGroupSummaryDto;
import app.mizan.banking.web.MatchItemDto;
import app.mizan.banking.web.MatchSuggestionDto;
import app.mizan.banking.web.CashCountDto;
import app.mizan.banking.web.MoneyAccountDto;
import app.mizan.platform.security.Permission;
import app.mizan.platform.text.ArabicText;
import app.mizan.platform.time.AppClock;
import app.mizan.platform.web.CursorPage;
import app.mizan.platform.web.DomainException;
import app.mizan.platform.web.PageResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The read side of the banking endpoints (docs/spec/banking.md 11): pages, DTOs and the candidate finder. */
@Service
public class BankingReads {

    /** What the caller may do, for {@link MatchGroupActionsDto}. */
    public record Caller(UUID userId, Predicate<Permission> has) {
    }

    private final JdbcClient jdbc;
    private final AppClock clock;
    private final MatchGroupStore store;
    private final MoneyAccountService accounts;
    private final CandidateLoader loader;
    private final BankRuleService rules;
    private final BankingSettings settings;
    private final JsonMapper json;

    BankingReads(JdbcClient jdbc, AppClock clock, MatchGroupStore store, MoneyAccountService accounts,
            CandidateLoader loader, BankRuleService rules, BankingSettings settings, JsonMapper json) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.store = store;
        this.accounts = accounts;
        this.loader = loader;
        this.rules = rules;
        this.settings = settings;
        this.json = json;
    }

    // --- money accounts ---------------------------------------------------------------------------------------------

    @Transactional(readOnly = true)
    public PageResponse<MoneyAccountDto> moneyAccounts(UUID entityId, MoneyAccountState state, int page, int size) {
        return moneyAccounts(entityId, state, page, size, false);
    }

    @Transactional(readOnly = true)
    public PageResponse<MoneyAccountDto> moneyAccounts(UUID entityId, MoneyAccountState state, int page, int size,
            boolean includeCounts) {
        long total = jdbc.sql("""
                        select count(*) from banking.money_account m
                        where m.entity_id = :e and (cast(:state as text) is null or m.state = :state)
                        """)
                .param("e", entityId).param("state", state == null ? null : state.name())
                .query(Long.class).single();
        List<MoneyAccountDto> items = jdbc.sql("select " + MoneyAccountService.DETAIL_COLUMNS + """
                        , (select count(*) from banking.bank_line l where l.money_account_id = m.id
                                  and l.state = 'UNMATCHED') as unmatched_count
                        , (select count(*) from banking.bank_line l where l.money_account_id = m.id
                                  and l.state = 'PROPOSED') as proposed_count
                        from banking.money_account m
                        where m.entity_id = :e and (cast(:state as text) is null or m.state = :state)
                        order by m.code, m.id
                        limit :limit offset :offset
                        """)
                .param("e", entityId).param("state", state == null ? null : state.name())
                .param("limit", size).param("offset", PageResponse.offset(page, size))
                .query((rs, n) -> {
                    MoneyAccountDetails d = MoneyAccountService.mapDetails(rs, n);
                    MoneyAccountView a = d.account();
                    return new MoneyAccountDto(a.id(), a.code(), a.kind(), a.name(), a.bankPartyId(), a.bankName(),
                            a.currency(), a.ibanLast4(), a.ledgerAccountId(), a.openingBalanceMinor(),
                            a.openingDate(), a.state(), a.lastStatementId(), a.lastStatementEndDate(),
                            a.lastClosingBalanceMinor(), a.statementGapMinor(), rs.getLong("unmatched_count"),
                            rs.getLong("proposed_count"), a.version(), d.cashBalanceMinor(), d.custodianUserId(),
                            d.settledByMoneyAccountId(), d.fileFormat(),
                            includeCounts && a.kind() == app.mizan.banking.MoneyAccountKind.CASH_BOX
                                    ? cashCounts(a.id()) : null);
                })
                .list();
        return PageResponse.of(items, page, size, total);
    }

    /** The cash counts of a cash box, newest first. */
    public List<CashCountDto> cashCounts(UUID moneyAccountId) {
        return jdbc.sql("""
                        select statement_id, number, money_account_id, counted_on, counted_minor, book_minor,
                               variance_minor, state, approval_request_id, counted_by
                        from banking.v_cash_count where money_account_id = :id
                        order by counted_on desc, number desc
                        """)
                .param("id", moneyAccountId)
                .query((rs, n) -> new CashCountDto(rs.getObject("statement_id", UUID.class), rs.getString("number"),
                        rs.getObject("money_account_id", UUID.class), Sql.date(rs, "counted_on"),
                        rs.getLong("counted_minor"), rs.getLong("book_minor"), rs.getLong("variance_minor"),
                        rs.getString("state"), rs.getObject("approval_request_id", UUID.class),
                        rs.getObject("counted_by", UUID.class)))
                .list();
    }

    // --- bank lines -------------------------------------------------------------------------------------------------

    /** Filters of {@code GET /api/bank-lines}. */
    public record LineFilter(UUID moneyAccountId, List<BankLineState> states, UUID statementId,
            LocalDate valueDateFrom, LocalDate valueDateTo, Long amountMinor, String q, boolean leftover) {

        public LineFilter(UUID moneyAccountId, List<BankLineState> states, UUID statementId, LocalDate valueDateFrom,
                LocalDate valueDateTo, Long amountMinor, String q) {
            this(moneyAccountId, states, statementId, valueDateFrom, valueDateTo, amountMinor, q, false);
        }
    }

    @Transactional(readOnly = true)
    public CursorPage<BankLineDto> bankLines(UUID entityId, LineFilter f, String cursor, int limit) {
        LocalDate afterDate = null;
        UUID afterId = null;
        if (cursor != null && !cursor.isBlank()) {
            try {
                String decoded = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
                int bar = decoded.indexOf('|');
                afterDate = LocalDate.parse(decoded.substring(0, bar));
                afterId = UUID.fromString(decoded.substring(bar + 1));
            } catch (RuntimeException e) {
                throw DomainException.badRequest("invalid_cursor", "The cursor is not one this endpoint returned.");
            }
        }
        String q = f.q() == null || f.q().isBlank() ? null : ArabicText.normalizeForMatch(f.q());
        List<String> states = f.states() == null ? List.of() : f.states().stream().map(Enum::name).toList();
        List<BankLineRow> rows = jdbc.sql("select " + BankLineRow.COLUMNS + """
                         from banking.bank_line l
                        where l.entity_id = :e
                          and (cast(:account as uuid) is null or l.money_account_id = :account)
                          and (cast(:statement as uuid) is null or l.statement_id = :statement)
                          and (cardinality(cast(:states as text[])) = 0 or l.state = any(cast(:states as text[])))
                          and (cast(:from as date) is null or l.value_date >= :from)
                          and (cast(:to as date) is null or l.value_date <= :to)
                          and (cast(:amount as bigint) is null or abs(l.amount_minor) = :amount)
                          and (cast(:q as text) is null or l.narration_normalized like '%' || :q || '%'
                               or public.word_similarity(:q, l.narration_normalized) >= 0.5
                               or l.reference_normalized like '%' || :q || '%')
                          and (not :leftover or """ + SuggestionPort.IS_LEFTOVER + """
                               )
                          and (cast(:afterDate as date) is null or (l.value_date, l.id) > (:afterDate, :afterId))
                        order by l.value_date, l.id
                        limit :limit
                        """)
                .param("e", entityId)
                .param("account", f.moneyAccountId())
                .param("statement", f.statementId())
                .param("states", Sql.textArray(states))
                .param("from", f.valueDateFrom())
                .param("to", f.valueDateTo())
                .param("amount", f.amountMinor() == null ? null : Math.abs(f.amountMinor()))
                .param("q", q)
                .param("leftover", f.leftover())
                .param("afterDate", afterDate)
                .param("afterId", afterId)
                .param("limit", limit + 1)
                .query(BankLineRow::map)
                .list();
        boolean more = rows.size() > limit;
        List<BankLineRow> page = more ? rows.subList(0, limit) : rows;
        List<BankLineDto> items = lineDtos(page);
        if (!more) {
            return CursorPage.last(items);
        }
        BankLineRow last = page.getLast();
        String next = Base64.getUrlEncoder().withoutPadding()
                .encodeToString((last.valueDate() + "|" + last.id()).getBytes(StandardCharsets.UTF_8));
        return CursorPage.of(items, next);
    }

    List<BankLineDto> lineDtos(List<BankLineRow> rows) {
        List<UUID> groupIds = rows.stream().map(BankLineRow::matchGroupId).filter(java.util.Objects::nonNull)
                .distinct().toList();
        Map<UUID, MatchGroupSummaryDto> summaries = new HashMap<>();
        if (!groupIds.isEmpty()) {
            jdbc.sql("select " + MatchGroupStore.COLUMNS
                            + " from banking.match_group g where g.id = any(cast(:ids as uuid[]))")
                    .param("ids", Sql.uuidArray(groupIds))
                    .query(store::map)
                    .list()
                    .forEach(g -> summaries.put(g.id(), new MatchGroupSummaryDto(g.id(), g.state(), g.actorKind(),
                            g.strategy(), g.ambiguous(), g.differenceMinor(), g.proposedBy(), g.claimedBy(),
                            g.claimExpiresAt(), g.version())));
        }
        Map<UUID, BankLineAiSuggestion> suggestions = SuggestionPort.suggestions(jdbc, json,
                rows.stream().map(BankLineRow::id).toList());
        return rows.stream().map(l -> new BankLineDto(l.id(), l.moneyAccountId(), l.statementId(),
                l.statementLineId(), l.lineNo(), l.bookingDate(), l.valueDate(), l.amountMinor(), l.currency(),
                l.narration(), l.reference(), l.bankReference(), l.transactionCode(), l.state(), l.category(),
                l.categoryReference(), l.bankRuleId(), l.bankRuleVersion(),
                l.matchGroupId() == null ? null : summaries.get(l.matchGroupId()), l.version(), l.matchGroupId(),
                BankLineAiSuggestionDto.of(suggestions.get(l.id()))))
                .toList();
    }

    Optional<BankLineRow> line(UUID entityId, UUID id) {
        return jdbc.sql("select " + BankLineRow.COLUMNS + " from banking.bank_line l where l.id = :id and l.entity_id = :e")
                .param("id", id).param("e", entityId).query(BankLineRow::map).optional();
    }

    // --- bank rules -------------------------------------------------------------------------------------------------

    @Transactional(readOnly = true)
    public PageResponse<BankRuleDto> bankRules(UUID entityId, BankRuleState state, String code, int page, int size) {
        List<BankRuleView> all = rules.list(entityId).stream()
                .filter(r -> state == null || r.state() == state)
                .filter(r -> code == null || code.isBlank() || r.code().equals(code.strip()))
                .toList();
        List<BankRuleView> slice = all.stream().skip(PageResponse.offset(page, size)).limit(size).toList();
        Map<UUID, Long> counts = new HashMap<>();
        if (!slice.isEmpty()) {
            jdbc.sql("""
                            select bank_rule_id, count(*) as n from banking.bank_line
                            where bank_rule_id = any(cast(:ids as uuid[])) group by bank_rule_id
                            """)
                    .param("ids", Sql.uuidArray(slice.stream().map(BankRuleView::id).toList()))
                    .query((rs, n) -> counts.put(rs.getObject("bank_rule_id", UUID.class), rs.getLong("n")))
                    .list();
        }
        return PageResponse.of(slice.stream().map(r -> ruleDto(r, counts.getOrDefault(r.id(), 0L))).toList(), page,
                size, all.size());
    }

    public BankRuleDto ruleDto(BankRuleView r) {
        long count = jdbc.sql("select count(*) from banking.bank_line where bank_rule_id = :id")
                .param("id", r.id()).query(Long.class).single();
        return ruleDto(r, count);
    }

    private static BankRuleDto ruleDto(BankRuleView r, long count) {
        return new BankRuleDto(r.id(), r.code(), r.ruleVersion(), r.name(), r.state(), r.priority(),
                r.moneyAccountId(), r.direction(), r.narrationAny(), r.referencePrefix(), r.amountMinMinor(),
                r.amountMaxMinor(), r.category(), r.transferReferencePrefix(), r.createdBy(), r.createdAt(),
                r.activatedBy(), r.activatedAt(), r.supersededAt(), count, r.version());
    }

    @Transactional(readOnly = true)
    public Optional<BankRuleView> rule(UUID entityId, UUID id) {
        return rules.find(id).filter(r -> r.entityId().equals(entityId));
    }

    // --- match groups -----------------------------------------------------------------------------------------------

    @Transactional(readOnly = true)
    public Optional<MatchGroupView> group(UUID entityId, UUID id) {
        return store.find(id).filter(g -> g.entityId().equals(entityId));
    }

    @Transactional(readOnly = true)
    public MatchGroupDto groupDto(MatchGroupView g, Caller caller) {
        Map<UUID, BankLineRow> lines = new HashMap<>();
        store.lines(g.id()).forEach(l -> lines.put(l.id(), l));
        List<MatchBankLineDto> bankLines = new ArrayList<>();
        List<MatchAllocationDto> allocations = new ArrayList<>();
        for (MatchItemView item : g.items()) {
            if (item.side() == MatchSide.BANK_LINE) {
                BankLineRow l = lines.get(item.bankLineId());
                if (l != null) {
                    bankLines.add(new MatchBankLineDto(l.id(), l.lineNo(), l.bookingDate(), l.valueDate(),
                            item.amountMinor(), l.narration(), l.reference()));
                }
            } else {
                allocations.add(new MatchAllocationDto(item.accountKey(), item.openItemKey(), item.openItemId(),
                        item.partyId(), item.amountMinor()));
            }
        }
        bankLines.sort(Comparator.comparingInt(MatchBankLineDto::lineNo));
        List<MatchAlternativeDto> alternatives = new ArrayList<>();
        JsonNode alts = g.alternatives();
        if (alts != null && alts.isArray()) {
            for (JsonNode alt : alts) {
                List<MatchAllocationDto> members = new ArrayList<>();
                JsonNode items = alt.get("openItems");
                if (items != null) {
                    for (JsonNode i : items) {
                        members.add(new MatchAllocationDto(i.path("accountKey").asString(),
                                i.path("openItemKey").asString(), null, null, i.path("amountMinor").asLong()));
                    }
                }
                alternatives.add(new MatchAlternativeDto(members, alt.path("differenceMinor").asLong()));
            }
        }
        Integer approvalVersion = null;
        if (g.approvalRequestId() != null) {
            approvalVersion = jdbc.sql("select version from approval_request where id = :id and state = 'PENDING'")
                    .param("id", g.approvalRequestId()).query(Integer.class).optional().orElse(null);
        }
        Instant now = clock.instant();
        boolean proposed = g.state() == MatchGroupState.PROPOSED;
        boolean self = caller.userId() != null && caller.userId().equals(g.proposedBy());
        boolean approver = caller.has().test(Permission.MATCHES_APPROVE);
        boolean leaseLive = g.claimedBy() != null && g.claimExpiresAt() != null && g.claimExpiresAt().isAfter(now);
        boolean mine = leaseLive && g.claimedBy().equals(caller.userId());
        boolean reviewable = proposed && !g.ambiguous() && g.approvalRequestId() != null;
        MatchGroupActionsDto actions = new MatchGroupActionsDto(
                approver && reviewable && !self && (!leaseLive || mine),
                approver && proposed && mine,
                approver && reviewable && mine && !self,
                approver && reviewable && mine && !self,
                approver && g.state() == MatchGroupState.APPROVED,
                caller.has().test(Permission.MATCHES_PROPOSE) && proposed && g.ambiguous());
        List<MatchItemDto> items = g.items().stream().map(i -> new MatchItemDto(i.id(), i.side(), i.bankLineId(),
                i.accountKey(), i.openItemKey(), i.openItemId(), i.partyId(), i.amountMinor())).toList();
        return new MatchGroupDto(g.id(), g.moneyAccountId(), g.state(), g.actorKind(), g.strategy(), g.ruleVersion(),
                g.ambiguous(), g.searchComplete(), g.currency(), g.amountMinor(), g.allocatedMinor(),
                g.differenceMinor(), g.differenceAccountKey(), g.toleranceMinor(), g.valueDate(), bankLines,
                allocations, alternatives, g.evidence(), g.note(), g.proposedBy(), g.proposedAt(),
                g.approvalRequestId(), approvalVersion, g.approvedBy(), g.approvedAt(), g.rejectedBy(),
                g.rejectedAt(), g.rejectionReason(), g.reversedBy(), g.reversedAt(), g.reversalReason(),
                g.claimedBy(), g.claimExpiresAt(), g.version(), actions, items,
                aiCorrelationId(g), g.actorKind() == MatchActorKind.AI ? g.evidence() : null);
    }

    private static UUID aiCorrelationId(MatchGroupView g) {
        String id = g.actorKind() == MatchActorKind.AI && g.evidence() != null
                ? g.evidence().path("aiCorrelationId").asString("") : "";
        return id.isEmpty() ? null : UUID.fromString(id);
    }

    // --- candidate finder -------------------------------------------------------------------------------------------

    @Transactional(readOnly = true)
    public MatchCandidatesResponse candidates(UUID entityId, UUID bankLineId, int limit, boolean includeSuggestions) {
        BankLineRow line = line(entityId, bankLineId)
                .orElseThrow(() -> DomainException.notFound("bank_line", bankLineId));
        boolean ambiguousHold = line.state() == BankLineState.PROPOSED && line.matchGroupId() != null
                && store.find(line.matchGroupId()).map(MatchGroupView::ambiguous).orElse(false);
        if (line.state() != BankLineState.UNMATCHED && !ambiguousHold) {
            throw new DomainException("bank_line_not_unmatched", "Bank line " + line.lineNo() + " is " + line.state()
                    + "; candidates are listed for UNMATCHED lines and lines of an ambiguous match.",
                    HttpStatus.CONFLICT);
        }
        CandidatePool pool = loader.pool(entityId, line.currency());
        long amount = line.amountMinor();
        List<CandidateItem> items = pool.allItems().stream()
                .filter(i -> Long.signum(pool.available(i)) == Long.signum(amount))
                .toList();
        Map<UUID, Double> similarity = similarity(line.narrationNormalized(), items, pool);
        Long tolerance = null;
        record Scored(CandidateItem item, long available, long delta, int bd, double sim, double score,
                List<String> reasons) {
        }
        List<Scored> scored = new ArrayList<>();
        for (CandidateItem item : items) {
            long available = pool.available(item);
            long delta = Math.abs(amount) - Math.abs(available);
            int bd = pool.businessDays(item.openedOn(), line.valueDate());
            double sim = item.partyId() == null ? 0 : similarity.getOrDefault(item.partyId(), 0.0);
            long partyTolerance = pool.tolerances().tolerance(item.partyId(), line.valueDate(), amount);
            tolerance = tolerance == null ? partyTolerance : Math.min(tolerance, partyTolerance);
            double score = 0.5 * (1 - Math.min(1.0, (double) Math.abs(delta) / Math.abs(amount)))
                    + 0.3 / (1 + Math.abs(bd)) + 0.2 * sim;
            List<String> reasons = new ArrayList<>();
            if (delta == 0) {
                reasons.add("amount_exact");
            } else if (Math.abs(delta) <= partyTolerance) {
                reasons.add("amount_within_tolerance");
            } else if (delta > 0) {
                reasons.add("line_larger");
            } else {
                reasons.add("item_larger");
            }
            reasons.add(item.inWindow(line.valueDate()) ? "within_window" : "outside_window");
            if (sim >= 0.5) {
                reasons.add("narration_names_party");
            }
            String token = item.token();
            if (token != null && line.narrationNormalized() != null
                    && line.narrationNormalized().contains(token.toLowerCase(java.util.Locale.ROOT))) {
                reasons.add("reference_in_narration");
            }
            scored.add(new Scored(item, available, delta, bd, sim, round(score), reasons));
        }
        scored.sort(Comparator.comparingDouble(Scored::score).reversed()
                .thenComparing(s -> s.item().openedOn())
                .thenComparing(s -> s.item().itemKey()));
        List<MatchCandidateDto> candidates = new ArrayList<>();
        int rank = 0;
        for (Scored s : scored) {
            if (rank >= limit) {
                break;
            }
            CandidateItem i = s.item();
            candidates.add(new MatchCandidateDto(++rank, i.id(), i.itemKey(), i.accountKey(), i.accountCode(),
                    i.partyId(), i.partyCode(), i.openedOn(), i.balanceMinor(), s.available(), s.delta(), s.bd(),
                    round(s.sim()), s.score(), s.reasons(), s.available()));
        }
        List<MatchSuggestionDto> suggestions = List.of();
        if (includeSuggestions && line.state() == BankLineState.UNMATCHED) {
            MatchEngine engine = new MatchEngine(settings.engineSettings(), System::nanoTime);
            MatchEngine.Run run = engine.run(List.of(line.toLineView()), pool, store.blockedSignatures(entityId));
            suggestions = new ArrayList<>();
            for (MatchEngine.Decision d : run.decisions()) {
                for (Solution s : d.solutions()) {
                    suggestions.add(new MatchSuggestionDto(d.strategy(), d.ambiguous(),
                            s.allocations().stream().map(a -> new MatchAllocationDto(a.item().accountKey(),
                                    a.item().itemKey(), a.item().id(), a.item().partyId(), a.amountMinor())).toList(),
                            s.differenceMinor(), s.differenceAccountKey()));
                }
            }
        }
        return new MatchCandidatesResponse(line.id(), amount, line.currency(), line.valueDate(),
                tolerance == null ? 0 : tolerance, candidates, suggestions);
    }

    /** pg_trgm word similarity of each party's normalized names to the narration (best name wins). */
    private Map<UUID, Double> similarity(String narration, Collection<CandidateItem> items, CandidatePool pool) {
        Map<UUID, Double> best = new HashMap<>();
        if (narration == null || narration.isBlank()) {
            return best;
        }
        Set<UUID> parties = new java.util.LinkedHashSet<>();
        items.forEach(i -> {
            if (i.partyId() != null) {
                parties.add(i.partyId());
            }
        });
        if (parties.isEmpty()) {
            return best;
        }
        List<UUID> ids = new ArrayList<>();
        List<String> names = new ArrayList<>();
        loader.partyNames(parties).forEach((party, list) -> list.forEach(name -> {
            String normalized = ArabicText.normalizeForMatch(name);
            if (normalized != null && !normalized.isBlank()) {
                ids.add(party);
                names.add(stripPlaceholder(normalized));
            }
        }));
        if (ids.isEmpty()) {
            return best;
        }
        jdbc.sql("""
                        select t.id, public.word_similarity(t.name, :narration) as s
                        from unnest(cast(:ids as uuid[]), cast(:names as text[])) as t(id, name)
                        """)
                .param("narration", narration)
                .param("ids", Sql.uuidArray(ids))
                .param("names", Sql.textArray(names))
                .query((rs, n) -> best.merge(rs.getObject("id", UUID.class), rs.getDouble("s"), Math::max))
                .list();
        return best;
    }

    /** Drops a parenthesized note such as "(شركة وهمية)" (fictional company) from a party name. */
    private static String stripPlaceholder(String name) {
        return name.replaceAll("\\s*\\([^)]*\\)\\s*", " ").strip();
    }

    private static double round(double value) {
        return Math.round(value * 10_000) / 10_000.0;
    }

    /** The money account in the caller's entity or 404. */
    MoneyAccountView account(UUID entityId, UUID id) {
        return accounts.find(id).filter(a -> a.entityId().equals(entityId))
                .orElseThrow(() -> new DomainException("not_found", "No such money account.", HttpStatus.NOT_FOUND));
    }
}
