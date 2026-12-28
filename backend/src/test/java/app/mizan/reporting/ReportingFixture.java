package app.mizan.reporting;

import static app.mizan.platform.tenancy.TestTenants.createEntity;
import static app.mizan.platform.tenancy.TestTenants.createTenant;
import static app.mizan.platform.tenancy.TestTenants.createUser;

import app.mizan.TestcontainersConfiguration;
import app.mizan.platform.ids.Ids;
import app.mizan.seed.generator.GeneratedWorld;
import app.mizan.seed.generator.GeneratorConfig;
import app.mizan.seed.generator.WorldGenerator;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Upstream rows for the reporting ITs, inserted by SQL as the database owner (reporting reads other modules only through
 * their views). The data comes from the deterministic generator world ({@link GeneratorConfig#defaults()}): the go-live
 * opening balances, the November deliveries (forward, exchanges, return pickups) of the providers' November statements,
 * their verified remittances and the bank lines that settle them. Every journal is balanced and inserts all of its lines
 * in one statement (the ledger triggers' rules); open items are rebuilt from the postings.
 */
final class ReportingFixture {

    static final GeneratedWorld WORLD = WorldGenerator.generate(GeneratorConfig.defaults());
    static final LocalDate TODAY = GeneratorConfig.BUSINESS_DATE;
    static final LocalDate CUT_OVER = GeneratorConfig.CUT_OVER;

    /** Account code, system key, type, control, exportable. */
    record AccountSpec(String code, String systemKey, String type, boolean control, boolean exportable) {
    }

    static final List<AccountSpec> CHART = List.of(
            new AccountSpec("1110", null, "ASSET", false, true),
            new AccountSpec("1120", null, "ASSET", false, true),
            new AccountSpec("1200", "CASH_AT_COURIER", "ASSET", true, true),
            new AccountSpec("1210", "REMITTANCE_IN_TRANSIT", "ASSET", true, true),
            new AccountSpec("1410", "VAT_INPUT", "ASSET", false, true),
            new AccountSpec("2100", "PROVIDER_PAYABLE", "LIABILITY", true, true),
            new AccountSpec("2900", "SUSPENSE", "LIABILITY", false, true),
            new AccountSpec("3900", "OPENING_BALANCE_CLEARING", "EQUITY", false, false),
            new AccountSpec("4100", "SALES", "INCOME", false, true),
            new AccountSpec("5210", "COURIER_FEES", "EXPENSE", false, true),
            new AccountSpec("5220", "BANK_CHARGES", "EXPENSE", false, true),
            new AccountSpec("6900", "COD_WRITE_OFF", "EXPENSE", false, true));

    /** One journal line: account code, signed functional amount, open-item key, party code. */
    record Line(String account, long amount, String key, String party) {

        static Line of(String account, long amount) {
            return new Line(account, amount, null, null);
        }
    }

    final JdbcClient owner = TestcontainersConfiguration.ownerJdbc();
    final UUID tenant;
    final UUID entity;
    final UUID user;
    final UUID calendar;
    final Map<String, UUID> accounts = new HashMap<>();
    final Map<String, UUID> periods = new HashMap<>();
    final Map<String, UUID> parties = new HashMap<>();
    final Map<String, UUID> moneyAccounts = new LinkedHashMap<>();
    final Map<String, String> moneyAccountLedger = new HashMap<>();
    private Instant clock = Instant.parse("2026-11-01T06:00:00Z");

    /** Sum of the bank amounts of the matches booked by {@link #build()}. */
    long matchedBankMinor;
    final List<String> exchangeAwbs = new ArrayList<>();
    final List<String> returnPickupAwbs = new ArrayList<>();

    private ReportingFixture(String entityCode) {
        tenant = createTenant("REAL");
        user = createUser(tenant, "finance-manager", "Farida Finance");
        entity = createEntity(tenant, entityCode);
        calendar = owner.sql("select calendar_id from legal_entity where id = :e").param("e", entity)
                .query(UUID.class).single();
        owner.sql("update tenant set as_of_date = :d where id = :t").param("d", TODAY).param("t", tenant).update();
    }

    /** An entity with a chart of accounts, periods, providers and money accounts, and no journals. */
    static ReportingFixture empty() {
        ReportingFixture f = new ReportingFixture("EG01");
        f.masterData();
        return f;
    }

    /** The generator world booked as reporting.md 10 describes. */
    static ReportingFixture build() {
        ReportingFixture f = empty();
        f.goLive();
        f.november();
        f.rebuildOpenItems();
        return f;
    }

    // --- master data ------------------------------------------------------------------------------------------------

    private void masterData() {
        for (AccountSpec spec : CHART) {
            UUID id = Ids.newId();
            boolean debit = spec.type().equals("ASSET") || spec.type().equals("EXPENSE");
            owner.sql("""
                            insert into ledger.account (id, tenant_id, entity_id, code, system_key, name_en, name_ar, type,
                                                        normal_side, is_control, exportable, created_at)
                            values (:id, :t, :e, :code, :key, :name, :name, :type, :side, :control, :exportable, now())
                            """)
                    .param("id", id).param("t", tenant).param("e", entity).param("code", spec.code())
                    .param("key", spec.systemKey())
                    .param("name", spec.systemKey() == null ? "Bank " + spec.code() : spec.systemKey())
                    .param("type", spec.type()).param("side", debit ? "DEBIT" : "CREDIT")
                    .param("control", spec.control()).param("exportable", spec.exportable())
                    .update();
            accounts.put(spec.code(), id);
        }
        period("OPENING", "OPENING", LocalDate.of(2026, 8, 1), LocalDate.of(2026, 10, 31));
        period("2026-11", "REGULAR", LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30));
        period("2026-12", "REGULAR", LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31));
        Set<String> providers = new HashSet<>();
        WORLD.goLive().pendingCod().forEach(p -> providers.add(p.providerCode()));
        WORLD.goLive().remittancesInTransit().forEach(p -> providers.add(p.providerCode()));
        WORLD.statements().forEach(s -> providers.add(s.providerCode()));
        providers.stream().sorted().forEach(code -> party(code, "PROVIDER", code + " Express"));
        for (GeneratedWorld.BankStatement bank : WORLD.bankStatements()) {
            if (moneyAccounts.containsKey(bank.moneyAccountCode())) {
                continue;
            }
            UUID bankParty = party("BANK-" + bank.moneyAccountCode(), "BANK", bank.bankNameEn());
            UUID id = Ids.newId();
            owner.sql("""
                            insert into banking.money_account (id, tenant_id, entity_id, code, kind, name, bank_party_id,
                                                               bank_name, currency, ledger_account_id, opening_date)
                            values (:id, :t, :e, :code, 'BANK', :name, :bank, :name, 'EGP', :ledger, :opening)
                            """)
                    .param("id", id).param("t", tenant).param("e", entity).param("code", bank.moneyAccountCode())
                    .param("name", bank.bankNameEn()).param("bank", bankParty)
                    .param("ledger", accounts.get(bank.ledgerAccountCode())).param("opening", CUT_OVER)
                    .update();
            moneyAccounts.put(bank.moneyAccountCode(), id);
            moneyAccountLedger.put(bank.moneyAccountCode(), bank.ledgerAccountCode());
        }
    }

    private void period(String code, String kind, LocalDate start, LocalDate end) {
        UUID id = Ids.newId();
        owner.sql("""
                        insert into ledger.fiscal_period (id, tenant_id, entity_id, code, kind, fiscal_year, start_date,
                                                          end_date, created_at)
                        values (:id, :t, :e, :code, :kind, 2026, :start, :end, now())
                        """)
                .param("id", id).param("t", tenant).param("e", entity).param("code", code).param("kind", kind)
                .param("start", start).param("end", end).update();
        periods.put(code, id);
    }

    UUID party(String code, String kind, String name) {
        UUID id = Ids.newId();
        owner.sql("""
                        insert into party (id, tenant_id, kind, code, name_en, name_ar)
                        values (:id, :t, :kind, :code, :name, :name)
                        """)
                .param("id", id).param("t", tenant).param("kind", kind).param("code", code).param("name", name)
                .update();
        parties.put(code, id);
        return id;
    }

    // --- journals ---------------------------------------------------------------------------------------------------

    String periodOf(LocalDate date) {
        return date.isBefore(CUT_OVER) ? "OPENING" : "%04d-%02d".formatted(date.getYear(), date.getMonthValue());
    }

    /** Books one balanced journal of a business event; returns the journal id. */
    UUID journal(String eventType, String eventKey, LocalDate date, String description, List<Line> lines) {
        return journal(eventType, eventKey, date, description, lines, null);
    }

    UUID journal(String eventType, String eventKey, LocalDate date, String description, List<Line> lines,
            UUID reverses) {
        long sum = lines.stream().mapToLong(Line::amount).sum();
        if (sum != 0) {
            throw new IllegalArgumentException("unbalanced journal " + eventKey + ": " + sum);
        }
        clock = clock.plusSeconds(1);
        UUID period = periods.get(periodOf(date));
        UUID event = null;
        if (reverses == null) {
            event = Ids.newId();
            owner.sql("""
                            insert into ledger.business_event (id, tenant_id, entity_id, event_type, event_key,
                                                               document_date, source_module, source_type, source_id,
                                                               payload, status, posted_at, created_at)
                            values (:id, :t, :e, :type, :key, :date, 'test', 'fixture', :id, '{}'::jsonb, 'POSTED',
                                    :at, :at)
                            """)
                    .param("id", event).param("t", tenant).param("e", entity).param("type", eventType)
                    .param("key", eventType + ":" + eventKey).param("date", date)
                    .param("at", Timestamp.from(clock)).update();
        }
        UUID journal = Ids.newId();
        owner.sql("""
                        insert into ledger.journal (id, tenant_id, entity_id, period_id, document_date, kind,
                                                    source_module, source_type, source_id, business_event_id,
                                                    generation, reverses_journal_id, description, created_at)
                        values (:id, :t, :e, :period, :date, :kind, 'test', 'fixture', :id, :event,
                                :generation, :reverses, :description, :at)
                        """)
                .param("id", journal).param("t", tenant).param("e", entity).param("period", period)
                .param("date", date).param("kind", reverses == null ? "RULE" : "REVERSAL").param("event", event)
                .param("generation", event == null ? null : 1).param("reverses", reverses)
                .param("description", description).param("at", Timestamp.from(clock)).update();
        StringBuilder sql = new StringBuilder("""
                insert into ledger.posting (id, tenant_id, entity_id, journal_id, line_no, account_id, txn_currency,
                                            txn_amount_minor, functional_amount_minor, open_item_key, party_id,
                                            document_date, period_id, created_at)
                values
                """);
        Map<String, Object> params = new LinkedHashMap<>();
        int no = 0;
        for (Line line : lines) {
            if (line.amount() == 0) {
                continue;
            }
            no++;
            if (no > 1) {
                sql.append(",\n");
            }
            sql.append("(:id%1$d, :t, :e, :j, %1$d, :a%1$d, 'EGP', :m%1$d, :m%1$d, :k%1$d, :p%1$d, :date, :period, :at)"
                    .formatted(no));
            params.put("id" + no, Ids.newId());
            params.put("a" + no, accounts.get(line.account()));
            params.put("m" + no, line.amount());
            params.put("k" + no, line.key());
            params.put("p" + no, line.party() == null ? null : parties.get(line.party()));
        }
        var spec = owner.sql(sql.toString()).param("t", tenant).param("e", entity).param("j", journal)
                .param("date", date).param("period", period).param("at", Timestamp.from(clock));
        for (var entry : params.entrySet()) {
            spec = spec.param(entry.getKey(), entry.getValue());
        }
        spec.update();
        return journal;
    }

    /** Recomputes the open items of the control accounts from the postings (idempotent upsert). */
    void rebuildOpenItems() {
        owner.sql("""
                        insert into ledger.open_item (id, tenant_id, entity_id, account_id, item_key, side, currency,
                                                      balance_minor, functional_balance_minor, original_minor, party_id,
                                                      opened_on, last_movement_on, closed_on, posting_count, created_at)
                        select gen_random_uuid(), p.tenant_id, p.entity_id, p.account_id, p.open_item_key, s.side, 'EGP',
                               s.balance, s.balance,
                               case when s.side = 'DEBIT' then s.debits else -s.credits end,
                               s.party_id, s.opened_on, s.last_on,
                               case when s.balance = 0 then s.last_on end, s.cnt, now()
                        from (select distinct p.tenant_id, p.entity_id, p.account_id, p.open_item_key
                              from ledger.posting p
                              where p.entity_id = :e and p.open_item_key is not null) p
                        cross join lateral (
                            select sum(x.functional_amount_minor) as balance,
                                   sum(greatest(x.functional_amount_minor, 0)) as debits,
                                   sum(greatest(-x.functional_amount_minor, 0)) as credits,
                                   (array_agg(case when x.functional_amount_minor > 0 then 'DEBIT' else 'CREDIT' end
                                              order by x.document_date, x.created_at, x.line_no))[1] as side,
                                   (array_agg(x.party_id order by x.party_id nulls last))[1] as party_id,
                                   min(x.document_date) as opened_on, max(x.document_date) as last_on,
                                   count(*)::int as cnt
                            from ledger.posting x
                            where x.entity_id = p.entity_id and x.account_id = p.account_id
                              and x.open_item_key = p.open_item_key) s
                        on conflict (entity_id, account_id, item_key) do update
                            set balance_minor = excluded.balance_minor,
                                functional_balance_minor = excluded.functional_balance_minor,
                                original_minor = excluded.original_minor,
                                last_movement_on = excluded.last_movement_on,
                                closed_on = excluded.closed_on,
                                posting_count = excluded.posting_count
                        """)
                .param("e", entity)
                .update();
    }

    long openItemBalance(String accountCode, String key) {
        return owner.sql("""
                        select coalesce(sum(functional_amount_minor), 0) from ledger.posting
                        where entity_id = :e and account_id = :a and open_item_key = :k
                        """)
                .param("e", entity).param("a", accounts.get(accountCode)).param("k", key)
                .query(Long.class).single();
    }

    // --- the generator world ----------------------------------------------------------------------------------------

    private void goLive() {
        GeneratedWorld.GoLive goLive = WORLD.goLive();
        List<Line> lines = new ArrayList<>();
        long total = 0;
        for (GeneratedWorld.PendingCodItem item : goLive.pendingCod()) {
            lines.add(new Line("1200", item.codMinor(), item.openItemKey(), item.providerCode()));
            total += item.codMinor();
        }
        for (GeneratedWorld.RemittanceInTransitItem item : goLive.remittancesInTransit()) {
            lines.add(new Line("1210", item.netMinor(), item.openItemKey(), item.providerCode()));
            total += item.netMinor();
        }
        for (GeneratedWorld.BankBalanceItem item : goLive.bankBalances()) {
            lines.add(Line.of(item.accountCode(), item.balanceMinor()));
            total += item.balanceMinor();
        }
        lines.add(Line.of("3900", -total));
        journal("GoLiveApproved", "golive", CUT_OVER.minusDays(1), "Opening balances at go-live", lines);
    }

    private void november() {
        Set<String> pending = new HashSet<>();
        WORLD.goLive().pendingCod().forEach(p -> pending.add(p.awb()));
        Map<String, GeneratedWorld.Shipment> shipments = new HashMap<>();
        WORLD.shipments().forEach(s -> shipments.put(s.awb(), s));
        Set<String> delivered = new HashSet<>();
        Set<String> remittances = new HashSet<>();
        WORLD.goLive().remittancesInTransit().forEach(r -> remittances.add(r.openItemKey()));

        for (GeneratedWorld.ProviderStatement statement : WORLD.statements()) {
            if (statement.revision() != 1 || statement.statementDate().isBefore(CUT_OVER)
                    || statement.statementDate().isAfter(TODAY)) {
                continue;
            }
            String provider = statement.providerCode();
            List<Line> remit = new ArrayList<>();
            long net = 0;
            for (GeneratedWorld.StatementLine line : statement.lines()) {
                GeneratedWorld.Shipment shipment = line.awb() == null ? null : shipments.get(line.awb());
                long fees = line.feesNetMinor();
                long vat = line.vatMinor();
                remit.add(Line.of("5210", fees));
                remit.add(Line.of("1410", vat));
                net -= fees + vat;
                if (shipment == null || shipment.referenceOnly() || line.codMinor() == 0) {
                    continue;
                }
                String key = "SHIPMENT:" + line.awb();
                boolean bookable = pending.contains(line.awb()) || delivered.contains(line.awb())
                        || !line.eventDate().isBefore(CUT_OVER);
                if (!bookable) {
                    continue;
                }
                if (!pending.contains(line.awb()) && delivered.add(line.awb())) {
                    String eventType = switch (shipment.kind()) {
                        case "EXCHANGE" -> "ExchangeDelivered";
                        case "RETURN_PICKUP" -> "ReturnPickupRefundPaidByCourier";
                        case "CASH_COLLECTION" -> "CashCollected";
                        default -> "OrderDelivered";
                    };
                    if (eventType.equals("ExchangeDelivered")) {
                        exchangeAwbs.add(line.awb());
                    } else if (eventType.equals("ReturnPickupRefundPaidByCourier")) {
                        returnPickupAwbs.add(line.awb());
                    }
                    journal(eventType, line.awb(), line.eventDate(), eventType + " " + line.awb(), List.of(
                            new Line("1200", line.codMinor(), key, provider), Line.of("4100", -line.codMinor())));
                }
                remit.add(new Line("1200", -line.codMinor(), key, provider));
                net += line.codMinor();
            }
            String remitKey = "REMIT:" + statement.statementKey();
            remit.add(new Line("1210", net, remitKey, provider));
            journal("RemittanceVerified", statement.statementKey(), statement.statementDate(),
                    "Remittance " + statement.statementKey(), merge(remit));
            remittances.add(remitKey);
        }

        for (GeneratedWorld.BankStatement bank : WORLD.bankStatements()) {
            String ledger = bank.ledgerAccountCode();
            UUID moneyAccount = moneyAccounts.get(bank.moneyAccountCode());
            UUID statementId = Ids.newId();
            for (GeneratedWorld.BankLine line : bank.lines()) {
                if (line.valueDate().isBefore(CUT_OVER) || line.valueDate().isAfter(TODAY)) {
                    continue;
                }
                List<String> keys = line.settlesStatementKeys().stream().map(k -> "REMIT:" + k)
                        .filter(remittances::contains).toList();
                if (keys.isEmpty() || line.amountMinor() <= 0) {
                    bankLine(moneyAccount, statementId, line, "UNMATCHED", null);
                    continue;
                }
                matchedLine(moneyAccount, statementId, line.lineNo(), line.valueDate(), line.amountMinor(),
                        line.narration(), line.reference(), "APPROVED", "MATCHED", "EXACT_REFERENCE", false,
                        keys.getFirst());
                bookMatch(ledger, line.reference(), line.valueDate(), line.amountMinor(), keys);
            }
        }
    }

    /** Books a bank match of a credit of {@code amount} against the open balances of the remittance keys. */
    UUID bookMatch(String ledger, String reference, LocalDate date, long amount, List<String> keys) {
        List<Line> lines = new ArrayList<>();
        lines.add(Line.of(ledger, amount));
        long allocated = 0;
        for (String key : keys) {
            long open = openItemBalance("1210", key);
            if (open == 0) {
                continue;
            }
            String provider = key.split(":")[1];
            lines.add(new Line("1210", -open, key, provider));
            allocated += open;
        }
        long difference = amount - allocated;
        if (difference < 0) {
            lines.add(Line.of("5220", -difference));
        } else if (difference > 0) {
            lines.add(Line.of("2900", -difference));
        }
        matchedBankMinor += amount;
        return journal("BankLineMatched", "M-" + Ids.newId(), date, "Bank match " + reference, lines);
    }

    private static List<Line> merge(List<Line> lines) {
        Map<String, Line> merged = new LinkedHashMap<>();
        for (Line line : lines) {
            String id = line.account() + "|" + line.key();
            merged.merge(id, line, (a, b) -> new Line(a.account(), a.amount() + b.amount(), a.key(), a.party()));
        }
        return merged.values().stream().filter(l -> l.amount() != 0).toList();
    }

    // --- banking rows -----------------------------------------------------------------------------------------------

    /**
     * A bank line with its match group and match items, in one statement (the group's balance check is a deferred
     * constraint trigger): the group allocates the whole amount to {@code openItemKey} in REMITTANCE_IN_TRANSIT.
     */
    UUID matchedLine(UUID moneyAccount, UUID statementId, int lineNo, LocalDate valueDate, long amount,
            String narration, String reference, String groupState, String lineState, String strategy,
            boolean ambiguous, String openItemKey) {
        UUID group = Ids.newId();
        boolean approved = groupState.equals("APPROVED");
        owner.sql("""
                        with g as (
                            insert into banking.match_group (id, tenant_id, entity_id, money_account_id, state, actor_kind,
                                strategy, rule_version, ambiguous, currency, amount_minor, allocated_minor,
                                difference_minor, value_date, signature, approved_at, proposed_at)
                            values (:group, :t, :e, :account, :state, 'RULE', :strategy, 'match-engine/1', :ambiguous,
                                'EGP', :amount, :amount, 0, :date,
                                encode(sha256(convert_to(cast(:group as text), 'UTF8')), 'hex'), :approvedAt,
                                :proposedAt)
                            returning id),
                        l as (
                            insert into banking.bank_line (id, tenant_id, entity_id, money_account_id, statement_id,
                                statement_line_id, line_no, booking_date, value_date, amount_minor, currency, narration,
                                narration_normalized, reference, reference_normalized, state, match_group_id)
                            select :line, :t, :e, :account, :statement, :statementLine, :lineNo, :date, :date, :amount,
                                'EGP', :narration, :narration, :reference, :reference, :lineState, g.id
                            from g
                            returning id)
                        insert into banking.match_item (id, tenant_id, entity_id, match_group_id, side, bank_line_id,
                            open_item_key, account_key, amount_minor)
                        select gen_random_uuid(), :t, :e, :group, 'BANK_LINE', l.id, null, null, :amount from l
                        union all
                        select gen_random_uuid(), :t, :e, :group, 'OPEN_ITEM', null, :key, 'REMITTANCE_IN_TRANSIT',
                            :amount from g
                        """)
                .param("group", group).param("t", tenant).param("e", entity).param("account", moneyAccount)
                .param("state", groupState).param("strategy", strategy).param("ambiguous", ambiguous)
                .param("amount", amount).param("date", valueDate)
                .param("approvedAt", approved ? Timestamp.from(clock) : null)
                .param("proposedAt", Timestamp.from(valueDate.atStartOfDay(java.time.ZoneOffset.UTC).toInstant()))
                .param("line", Ids.newId()).param("statement", statementId).param("statementLine", Ids.newId())
                .param("lineNo", lineNo).param("narration", narration == null ? "" : narration)
                .param("reference", reference).param("lineState", lineState).param("key", openItemKey)
                .update();
        return group;
    }

    UUID bankLine(UUID moneyAccount, UUID statementId, GeneratedWorld.BankLine line, String state, UUID group) {
        return bankLine(moneyAccount, statementId, line.lineNo(), line.valueDate(), line.amountMinor(),
                line.narration(), line.reference(), state, group);
    }

    UUID bankLine(UUID moneyAccount, UUID statementId, int lineNo, LocalDate valueDate, long amount, String narration,
            String reference, String state, UUID group) {
        UUID id = Ids.newId();
        owner.sql("""
                        insert into banking.bank_line (id, tenant_id, entity_id, money_account_id, statement_id,
                            statement_line_id, line_no, booking_date, value_date, amount_minor, currency, narration,
                            narration_normalized, reference, reference_normalized, state, match_group_id)
                        values (:id, :t, :e, :account, :statement, :statementLine, :lineNo, :date, :date, :amount, 'EGP',
                            :narration, :narration, :reference, :reference, :state, :group)
                        """)
                .param("id", id).param("t", tenant).param("e", entity).param("account", moneyAccount)
                .param("statement", statementId).param("statementLine", Ids.newId()).param("lineNo", lineNo)
                .param("date", valueDate).param("amount", amount)
                .param("narration", narration == null ? "" : narration).param("reference", reference)
                .param("state", state).param("group", group).update();
        return id;
    }

    // --- disputes and approvals -------------------------------------------------------------------------------------

    UUID exception(String provider, String awb, String state, long claimable, LocalDate deadline) {
        UUID id = Ids.newId();
        owner.sql("""
                        insert into disputes.exception_item (id, tenant_id, entity_id, type, state, evidence_key,
                            provider_party_id, awb, component, currency, exposure_minor, claimable_minor,
                            liability_rule, calendar_id, claim_window_bd, trigger_date, deadline_date, raised_on)
                        values (:id, :t, :e, 'DELIVERED_NOT_REMITTED', :state, :key, :provider, :awb, 'COD', 'EGP',
                            :amount, :amount, '{"rule": "COURIER_LIABLE"}'::jsonb, :calendar, 10, :trigger, :deadline,
                            :trigger)
                        """)
                .param("id", id).param("t", tenant).param("e", entity).param("state", state)
                .param("key", "DNR:" + awb + ":" + id).param("provider", parties.get(provider)).param("awb", awb)
                .param("amount", claimable).param("calendar", calendar).param("trigger", deadline.minusDays(14))
                .param("deadline", deadline).update();
        return id;
    }

    /** A claim with one line on the exception, a credit note of {@code amount} and its allocation on {@code on}. */
    void recovery(String provider, UUID exception, long amount, LocalDate on) {
        UUID claim = Ids.newId();
        owner.sql("""
                        insert into disputes.claim (id, tenant_id, entity_id, number, number_year, number_seq,
                            provider_party_id, state, currency, period_start, period_end, created_on)
                        values (:id, :t, :e, :number, 2026, :seq, :provider, 'DRAFT', 'EGP', :start, :on, :on)
                        """)
                .param("id", claim).param("t", tenant).param("e", entity)
                .param("number", "CLM-2026-" + Math.abs(claim.hashCode() % 100000))
                .param("seq", Math.abs(claim.hashCode() % 100000) + 1).param("provider", parties.get(provider))
                .param("start", on.withDayOfMonth(1)).param("on", on).update();
        owner.sql("""
                        insert into disputes.claim_line (id, tenant_id, entity_id, claim_id, exception_id, line_no,
                            claimed_minor)
                        values (:id, :t, :e, :claim, :exception, 1, :amount)
                        """)
                .param("id", Ids.newId()).param("t", tenant).param("e", entity).param("claim", claim)
                .param("exception", exception).param("amount", amount).update();
        UUID recovery = Ids.newId();
        owner.sql("""
                        insert into disputes.recovery (id, tenant_id, entity_id, claim_id, provider_party_id, kind,
                            state, document_number, document_date, currency, net_minor, amount_minor, receivable_key,
                            recorded_on)
                        values (:id, :t, :e, :claim, :provider, 'CREDIT_NOTE', 'ALLOCATED', :number, :on, 'EGP',
                            :amount, :amount, :key, :on)
                        """)
                .param("id", recovery).param("t", tenant).param("e", entity).param("claim", claim)
                .param("provider", parties.get(provider)).param("number", "CN-" + Math.abs(recovery.hashCode()))
                .param("on", on).param("amount", amount)
                .param("key", "REMIT:" + provider + ":CN-" + Math.abs(recovery.hashCode())).update();
        owner.sql("""
                        insert into disputes.recovery_allocation (id, tenant_id, entity_id, recovery_id, claim_id,
                            exception_id, amount_minor, allocated_on)
                        values (:id, :t, :e, :recovery, :claim, :exception, :amount, :on)
                        """)
                .param("id", Ids.newId()).param("t", tenant).param("e", entity).param("recovery", recovery)
                .param("claim", claim).param("exception", exception).param("amount", amount).param("on", on)
                .update();
    }

    UUID approval(String state, long amount) {
        UUID id = Ids.newId();
        owner.sql("""
                        insert into approval_request (id, tenant_id, entity_id, subject_type, subject_id, maker_id,
                            amount_minor, currency, required_levels, state, summary)
                        values (:id, :t, :e, 'WRITE_OFF', :subject, :maker, :amount, 'EGP', 1, :state, 'Write-off')
                        """)
                .param("id", id).param("t", tenant).param("e", entity).param("subject", Ids.newId())
                .param("maker", user).param("amount", amount).param("state", state).update();
        return id;
    }

    /** The first open Cash-at-courier item with a positive balance: key, provider code, balance. */
    record OpenCod(String key, String provider, long balance) {

        String awb() {
            return key.substring("SHIPMENT:".length());
        }
    }

    List<OpenCod> openCod() {
        return owner.sql("""
                        select p.open_item_key, pt.code, sum(p.functional_amount_minor) as balance
                        from ledger.posting p
                        join party pt on pt.id = p.party_id
                        where p.entity_id = :e and p.account_id = :a
                        group by p.open_item_key, pt.code
                        having sum(p.functional_amount_minor) > 0
                        order by p.open_item_key
                        """)
                .param("e", entity).param("a", accounts.get("1200"))
                .query((rs, n) -> new OpenCod(rs.getString(1), rs.getString(2), rs.getLong(3)))
                .list();
    }

    List<String> openRemittances() {
        return owner.sql("""
                        select p.open_item_key
                        from ledger.posting p
                        where p.entity_id = :e and p.account_id = :a
                        group by p.open_item_key
                        having sum(p.functional_amount_minor) > 0
                        order by p.open_item_key
                        """)
                .param("e", entity).param("a", accounts.get("1210"))
                .query(String.class)
                .list();
    }
}
