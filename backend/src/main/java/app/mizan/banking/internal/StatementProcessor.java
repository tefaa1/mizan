package app.mizan.banking.internal;

import app.mizan.banking.AutoMatchJob;
import app.mizan.banking.BankingJobs;
import app.mizan.banking.MatchingTopic;
import app.mizan.banking.MoneyAccountView;
import app.mizan.disputes.DisputesJobs;
import app.mizan.disputes.ExceptionDraft;
import app.mizan.disputes.ExceptionType;
import app.mizan.disputes.RaiseExceptions;
import app.mizan.intake.StatementPublished;
import app.mizan.platform.audit.Actor;
import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.events.EventHub;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.jobs.JobHandler;
import app.mizan.platform.jobs.JobQueue;
import app.mizan.platform.tenancy.TenantContext;
import app.mizan.platform.text.ArabicText;
import app.mizan.platform.web.DomainException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * {@code banking.process-statement} (docs/spec/banking.md 6.1): routes a published BANK statement to its money
 * account, checks continuity, snapshots its lines, categorizes them and wakes the matching engine.
 */
@Component
class StatementProcessor implements JobHandler {

    /** One statement as banking reads it from {@code intake.v_statement}. */
    record Statement(UUID id, UUID entityId, String kind, UUID counterpartyId, String statementRef, String currency,
            LocalDate periodStart, LocalDate periodEnd, long openingMinor, long closingMinor, int revision,
            UUID supersedesId, String state, String accountRef) {
    }

    /** One transaction line of the statement. */
    record Line(UUID id, int lineNo, LocalDate txnDate, LocalDate valueDate, String reference, long amountMinor,
            String currency, String description, JsonNode payload) {
    }

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final AuditLog audit;
    private final JobQueue jobs;
    private final EventHub hub;
    private final MoneyAccountService accounts;
    private final Categorizer categorizer;
    private final StatementTransitions transitions;
    private final CashCounts cashCounts;

    StatementProcessor(JdbcClient jdbc, JsonMapper json, AuditLog audit, JobQueue jobs, EventHub hub,
            MoneyAccountService accounts, Categorizer categorizer, StatementTransitions transitions,
            CashCounts cashCounts) {
        this.cashCounts = cashCounts;
        this.jdbc = jdbc;
        this.json = json;
        this.audit = audit;
        this.jobs = jobs;
        this.hub = hub;
        this.accounts = accounts;
        this.categorizer = categorizer;
        this.transitions = transitions;
    }

    @Override
    public String type() {
        return BankingJobs.PROCESS_STATEMENT;
    }

    @Override
    @Transactional
    public void handle(JsonNode payload) {
        process(json.treeToValue(payload, StatementPublished.class));
    }

    /** Processes one published statement; returns the number of lines created (0 when skipped or re-run). */
    @Transactional
    public int process(StatementPublished published) {
        Optional<Statement> found = statement(published.statementId());
        if (found.isEmpty()) {
            throw DomainException.notFound("statement", published.statementId());
        }
        Statement s = found.get();
        if ("CASH_COUNT".equals(s.kind())) {
            cashCounts.process(s.id());
            return 0;
        }
        if (!"BANK".equals(s.kind()) && !"CARD".equals(s.kind())) {
            audit.recordForEntity(s.entityId(), Actor.system(), "bankstatement.skipped", "statement", s.id().toString(),
                    "Skipped statement " + s.statementRef() + " of kind " + s.kind(), Map.of("kind", s.kind()));
            return 0;
        }
        boolean copied = jdbc.sql("select count(*) from banking.bank_line where statement_id = :s")
                .param("s", s.id()).query(Long.class).single() > 0;
        if (copied) {
            UUID accountId = jdbc.sql("select money_account_id from banking.bank_line where statement_id = :s limit 1")
                    .param("s", s.id()).query(UUID.class).single();
            transitions.matched(s.id(), "bank lines created");
            jobs.enqueue(BankingJobs.AUTO_MATCH, new AutoMatchJob(s.entityId(), accountId));
            return 0;
        }
        MoneyAccountView account = "CARD".equals(s.kind()) ? routeCard(s) : route(s);
        if (s.revision() > 1 || s.supersedesId() != null) {
            audit.recordForEntity(s.entityId(), Actor.system(), "bankstatement.revision_skipped", "statement",
                    s.id().toString(), "Bank statement revisions are not supported in R1: " + s.statementRef()
                            + " revision " + s.revision() + " skipped", Map.of("revision", s.revision()));
            return 0;
        }
        if (account.lastStatementEndDate() != null && !s.periodEnd().isAfter(account.lastStatementEndDate())) {
            audit.recordForEntity(s.entityId(), Actor.system(), "bankstatement.out_of_order", "statement",
                    s.id().toString(), "Statement " + s.statementRef() + " ends " + s.periodEnd()
                            + ", not after the last processed statement (" + account.lastStatementEndDate() + ")",
                    Map.of("periodEnd", s.periodEnd().toString(),
                            "lastStatementEndDate", account.lastStatementEndDate().toString()));
            return 0;
        }

        List<Line> lines = lines(s.id());
        long sum = lines.stream().mapToLong(Line::amountMinor).sum();
        if (s.openingMinor() + sum != s.closingMinor()) {
            throw new IllegalStateException("Statement " + s.statementRef() + " does not foot: opening "
                    + s.openingMinor() + " + lines " + sum + " <> closing " + s.closingMinor());
        }

        // continuity
        long expected;
        String expectedSource;
        if (account.lastClosingBalanceMinor() != null) {
            expected = account.lastClosingBalanceMinor();
            expectedSource = "PREVIOUS_STATEMENT";
        } else {
            Optional<Long> goLive = goLiveBalance(s.entityId(), account.code());
            expected = goLive.orElse(account.openingBalanceMinor());
            expectedSource = goLive.isPresent() ? "GO_LIVE_BANK_BALANCE" : "ACCOUNT_OPENING_BALANCE";
        }
        long gap = s.openingMinor() - expected;
        if (gap != 0) {
            raiseGap(s, account, expected, expectedSource, gap);
        }

        // snapshot
        UUID tenantId = TenantContext.require();
        int created = 0;
        for (Line line : lines) {
            String narration = ArabicText.canonicalize(line.description() == null ? "" : line.description());
            narration = narration == null ? "" : narration;
            String normalized = ArabicText.normalizeForMatch(narration);
            String reference = blankToNull(line.reference() == null ? null : ArabicText.canonicalize(line.reference()));
            String referenceNormalized = reference == null ? null : ArabicText.normalizeForMatch(reference);
            LocalDate booking = line.txnDate() != null ? line.txnDate() : line.valueDate();
            LocalDate value = line.valueDate() != null ? line.valueDate() : booking;
            created += jdbc.sql("""
                            insert into banking.bank_line (id, tenant_id, entity_id, money_account_id, statement_id,
                                statement_line_id, line_no, booking_date, value_date, amount_minor, currency, narration,
                                narration_normalized, reference, reference_normalized, bank_reference, transaction_code,
                                original_amount_minor, original_currency)
                            values (:id, :tenant, :entity, :account, :statement, :line, :lineNo, :booking, :value,
                                :amount, :currency, :narration, :normalized, :reference, :referenceNormalized,
                                :bankReference, :transactionCode, :originalAmount, :originalCurrency)
                            on conflict (tenant_id, statement_line_id) do nothing
                            """)
                    .param("id", Ids.newId())
                    .param("tenant", tenantId)
                    .param("entity", s.entityId())
                    .param("account", account.id())
                    .param("statement", s.id())
                    .param("line", line.id())
                    .param("lineNo", line.lineNo())
                    .param("booking", booking)
                    .param("value", value)
                    .param("amount", line.amountMinor())
                    .param("currency", account.currency())
                    .param("narration", narration)
                    .param("normalized", normalized == null ? "" : normalized)
                    .param("reference", reference)
                    .param("referenceNormalized", referenceNormalized)
                    .param("bankReference", text(line.payload(), "bankReference"))
                    .param("transactionCode", text(line.payload(), "transactionCode"))
                    .param("originalAmount", line.payload() != null && line.payload().hasNonNull("originalAmountMinor")
                            && line.payload().hasNonNull("originalCurrency")
                            ? line.payload().get("originalAmountMinor").asLong() : null)
                    .param("originalCurrency", line.payload() != null && line.payload().hasNonNull("originalAmountMinor")
                            ? text(line.payload(), "originalCurrency") : null)
                    .update();
        }
        jdbc.sql("""
                        update banking.money_account
                        set last_statement_id = :s, last_statement_end_date = :end, last_closing_balance_minor = :closing,
                            statement_gap_minor = statement_gap_minor + :gap, version = version + 1
                        where id = :id
                        """)
                .param("s", s.id()).param("end", s.periodEnd()).param("closing", s.closingMinor()).param("gap", gap)
                .param("id", account.id())
                .update();

        List<BankLineRow> rows = jdbc.sql("select " + BankLineRow.COLUMNS
                        + " from banking.bank_line l where l.statement_id = :s and l.state = 'UNMATCHED' "
                        + "order by l.line_no for update")
                .param("s", s.id()).query(BankLineRow::map).list();
        int categorized = categorizer.categorize(account, rows).size();

        transitions.matched(s.id(), "bank lines created");
        jobs.enqueue(BankingJobs.AUTO_MATCH, new AutoMatchJob(s.entityId(), account.id()));
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("moneyAccountId", account.id().toString());
        data.put("moneyAccountCode", account.code());
        data.put("lines", created);
        data.put("categorized", categorized);
        data.put("openingMinor", s.openingMinor());
        data.put("closingMinor", s.closingMinor());
        data.put("gapMinor", gap);
        audit.recordForEntity(s.entityId(), Actor.system(), "bankstatement.processed", "statement", s.id().toString(),
                "Processed bank statement " + s.statementRef() + " into " + account.code() + ": " + created
                        + " lines, " + categorized + " categorized" + (gap != 0 ? ", gap " + gap : ""), data);
        hub.publish(MatchingTopic.NAME, MatchingTopic.LINES_CHANGED,
                new MatchingTopic.LinesChanged(account.id(), s.id(), created, categorized));
        return created;
    }

    private MoneyAccountView route(Statement s) {
        List<MoneyAccountView> candidates = jdbc.sql("select " + MoneyAccountService.COLUMNS + """
                         from banking.money_account m
                        where m.entity_id = :e and m.kind = 'BANK' and m.state = 'ACTIVE' and m.currency = :currency
                          and m.bank_party_id = :party
                        order by m.code
                        for update
                        """)
                .param("e", s.entityId())
                .param("currency", s.currency())
                .param("party", s.counterpartyId())
                .query(MoneyAccountService::map)
                .list();
        String ref = refKey(s.accountRef());
        List<MoneyAccountView> exact = ref == null ? List.of()
                : candidates.stream().filter(a -> ref.equals(refKey(a.accountRef()))).toList();
        if (exact.size() == 1) {
            return exact.getFirst();
        }
        List<MoneyAccountView> compatible = candidates.stream()
                .filter(a -> ref == null || a.accountRef() == null || ref.equals(refKey(a.accountRef()))).toList();
        if (compatible.size() == 1) {
            return compatible.getFirst();
        }
        if (compatible.isEmpty()) {
            throw DomainException.conflict("money_account_not_found", "No ACTIVE " + s.currency() + " bank account of "
                    + "this bank" + (ref == null ? "" : " with account ref " + s.accountRef())
                    + " receives statement " + s.statementRef() + "; create it and retry the job.");
        }
        throw DomainException.conflict("money_account_ambiguous", compatible.size() + " bank accounts could receive "
                + "statement " + s.statementRef() + "; give them account refs and retry the job.");
    }

    /** A CARD statement goes to the ACTIVE CARD account whose code or account ref is the statement account ref. */
    private MoneyAccountView routeCard(Statement s) {
        List<MoneyAccountView> candidates = jdbc.sql("select " + MoneyAccountService.COLUMNS + """
                         from banking.money_account m
                        where m.entity_id = :e and m.kind = CARD and m.state = ACTIVE and m.currency = :currency
                        order by m.code
                        for update
                        """)
                .param("e", s.entityId()).param("currency", s.currency())
                .query(MoneyAccountService::map).list();
        String ref = refKey(s.accountRef());
        List<MoneyAccountView> exact = ref == null ? List.of() : candidates.stream()
                .filter(a -> ref.equals(refKey(a.code())) || ref.equals(refKey(a.accountRef()))).toList();
        if (exact.size() == 1) {
            return exact.getFirst();
        }
        if (candidates.size() == 1) {
            return candidates.getFirst();
        }
        throw DomainException.conflict(candidates.isEmpty() ? "money_account_not_found" : "money_account_ambiguous",
                "No single ACTIVE " + s.currency() + " card account receives statement " + s.statementRef()
                        + "; set its account ref and retry the job.");
    }

    private void raiseGap(Statement s, MoneyAccountView account, long expected, String source, long gap) {
        ObjectNode evidence = json.createObjectNode();
        evidence.put("moneyAccountId", account.id().toString());
        evidence.put("moneyAccountCode", account.code());
        evidence.put("previousStatementId", account.lastStatementId() == null ? null
                : account.lastStatementId().toString());
        evidence.put("expectedOpeningMinor", expected);
        evidence.put("expectedSource", source);
        evidence.put("statementOpeningMinor", s.openingMinor());
        evidence.put("gapMinor", gap);
        evidence.put("summaryEn", "Statement " + s.statementRef() + " opens at " + s.openingMinor()
                + " but the previous balance was " + expected + ".");
        UUID bank = account.bankPartyId() != null ? account.bankPartyId() : s.counterpartyId();
        if (bank != null) {
            jobs.enqueue(DisputesJobs.RAISE_EXCEPTIONS, new RaiseExceptions(List.of(new ExceptionDraft(s.entityId(),
                    ExceptionType.STATEMENT_GAP, "STATEMENT_GAP:" + s.id(), bank, null, null, s.id(), List.of(),
                    Math.abs(gap), account.currency(), s.periodStart() != null ? s.periodStart() : s.periodEnd(),
                    evidence))));
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("expectedOpeningMinor", expected);
        data.put("expectedSource", source);
        data.put("statementOpeningMinor", s.openingMinor());
        data.put("gapMinor", gap);
        audit.recordForEntity(s.entityId(), Actor.system(), "bankstatement.gap", "statement", s.id().toString(),
                "Statement " + s.statementRef() + " does not continue " + account.code() + ": gap " + gap, data);
    }

    Optional<Statement> statement(UUID id) {
        return jdbc.sql("""
                        select s.id, s.entity_id, s.kind, s.counterparty_party_id, s.statement_ref, s.currency,
                               s.period_start, s.period_end, s.opening_balance_minor, s.closing_balance_minor,
                               s.revision, s.supersedes_statement_id, s.state, s.account_ref
                        from intake.v_statement s where s.id = :id
                        """)
                .param("id", id)
                .query((rs, n) -> new Statement(rs.getObject("id", UUID.class), rs.getObject("entity_id", UUID.class),
                        rs.getString("kind"), rs.getObject("counterparty_party_id", UUID.class),
                        rs.getString("statement_ref"), rs.getString("currency").trim(),
                        Sql.date(rs, "period_start"), Sql.date(rs, "period_end"),
                        rs.getLong("opening_balance_minor"), rs.getLong("closing_balance_minor"),
                        rs.getInt("revision"), rs.getObject("supersedes_statement_id", UUID.class),
                        rs.getString("state"), rs.getString("account_ref")))
                .optional();
    }

    private List<Line> lines(UUID statementId) {
        List<Line> lines = new ArrayList<>();
        jdbc.sql("""
                        select l.id, l.line_no, l.txn_date, l.value_date, l.reference, l.amount_minor, l.currency,
                               l.description, l.payload::text as payload
                        from intake.v_statement_line l
                        where l.statement_id = :s and l.amount_minor <> 0
                        order by l.line_no, l.id
                        """)
                .param("s", statementId)
                .query((rs, n) -> {
                    String payload = rs.getString("payload");
                    lines.add(new Line(rs.getObject("id", UUID.class), rs.getInt("line_no"),
                            Sql.date(rs, "txn_date"), Sql.date(rs, "value_date"), rs.getString("reference"),
                            rs.getLong("amount_minor"), rs.getString("currency"), rs.getString("description"),
                            payload == null ? null : json.readTree(payload)));
                    return null;
                })
                .list();
        return lines;
    }

    /** The go-live bank balance of the account (OPENING_ITEMS line BANK_BALANCE with the account code), if any. */
    Optional<Long> goLiveBalance(UUID entityId, String moneyAccountCode) {
        return jdbc.sql("""
                        select l.amount_minor
                        from intake.v_statement_line l
                        join intake.v_statement s on s.id = l.statement_id
                        where s.entity_id = :e and s.kind = 'OPENING_ITEMS' and s.state <> 'SUPERSEDED'
                          and l.line_type = 'BANK_BALANCE' and upper(btrim(l.reference)) = :code
                        order by s.revision desc, s.published_at desc nulls last, l.line_no
                        limit 1
                        """)
                .param("e", entityId)
                .param("code", moneyAccountCode.toUpperCase(Locale.ROOT))
                .query(Long.class)
                .optional();
    }

    private static String text(JsonNode payload, String field) {
        if (payload == null || !payload.hasNonNull(field)) {
            return null;
        }
        return blankToNull(payload.get(field).asString());
    }

    private static String refKey(String ref) {
        if (ref == null || ref.isBlank()) {
            return null;
        }
        return ref.replaceAll("[\\s-]", "").toUpperCase(Locale.ROOT);
    }

    private static String blankToNull(String text) {
        return text == null || text.isBlank() ? null : text.strip();
    }
}
