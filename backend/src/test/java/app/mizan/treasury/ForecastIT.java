package app.mizan.treasury;

import static app.mizan.platform.tenancy.TestTenants.asSystem;
import static app.mizan.platform.tenancy.TestTenants.createEntity;
import static app.mizan.platform.tenancy.TestTenants.createTenant;
import static app.mizan.platform.tenancy.TestTenants.createUser;
import static app.mizan.platform.tenancy.TestTenants.inScope;
import static app.mizan.platform.tenancy.TestTenants.owner;
import static app.mizan.platform.tenancy.TestTenants.session;
import static app.mizan.platform.tenancy.TestTenants.sqlState;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import app.mizan.platform.ids.Ids;
import app.mizan.platform.tenancy.PlatformDataTest;
import app.mizan.platform.tenancy.PrincipalKind;
import app.mizan.treasury.internal.ForecastService;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * r2c 12.3 ForecastIT and GroupCashIT: a stored SNAPSHOT validates (MZ031 trigger) and is immutable (MZ008), payroll and
 * VAT reach the outflows, E2 with the provider-delay scenario moves NILE inflows from week 2 to week 3, E1 converts the
 * group at the latest SPOT rate, and nothing leaks to another entity. Upstream rows are inserted by SQL (SPEC 4.1).
 */
@PlatformDataTest
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ForecastIT {

    static final LocalDate TODAY = LocalDate.of(2026, 12, 2);

    @Autowired
    MockMvc mvc;

    @Autowired
    JsonMapper json;

    @Autowired
    ForecastService forecasts;

    @Autowired
    app.mizan.treasury.internal.ForecastInputsLoader loader;

    @Autowired
    TransactionTemplate transactions;

    @Autowired
    JdbcClient jdbc;

    final JdbcClient db = owner();
    UUID tenant;
    UUID entity;
    UUID other;
    UUID user;
    UUID nile;
    final Map<String, UUID> accounts = new HashMap<>();
    final Map<String, UUID> periods = new HashMap<>();
    Instant clock = Instant.parse("2026-11-01T06:00:00Z");

    @BeforeAll
    void world() throws Exception {
        tenant = createTenant("REAL");
        user = createUser(tenant, "treasurer", "Rania Treasurer");
        entity = createEntity(tenant, "EG01");
        other = createEntity(tenant, "SA01");
        db.sql("update legal_entity set functional_currency = 'SAR', country_pack = 'KSA' where id = :e")
                .param("e", other).update();
        db.sql("update tenant set as_of_date = :d where id = :t").param("d", TODAY).param("t", tenant).update();
        for (String[] a : new String[][] {{"1110", null, "ASSET", "DEBIT"}, {"1200", "CASH_AT_COURIER", "ASSET", "DEBIT"},
                {"1210", "REMITTANCE_IN_TRANSIT", "ASSET", "DEBIT"}, {"1400", "INPUT_VAT", "ASSET", "DEBIT"},
                {"2200", "OUTPUT_VAT", "LIABILITY", "CREDIT"}, {"2430", "PAYROLL_PAYABLE", "LIABILITY", "CREDIT"},
                {"3900", "OPENING_BALANCE_CLEARING", "EQUITY", "CREDIT"}}) {
            UUID id = Ids.newId();
            db.sql("""
                            insert into ledger.account (id, tenant_id, entity_id, code, system_key, name_en, name_ar, type,
                                                        normal_side, is_control, exportable, created_at)
                            values (:id, :t, :e, :code, :key, :code, :code, :type, :side, :control, true, now())
                            """).param("id", id).param("t", tenant).param("e", entity).param("code", a[0])
                    .param("key", a[1]).param("type", a[2]).param("side", a[3])
                    .param("control", a[0].equals("1200") || a[0].equals("1210") || a[0].equals("2430")).update();
            accounts.put(a[0], id);
        }
        period("OPENING", "OPENING", LocalDate.of(2026, 8, 1), LocalDate.of(2026, 10, 31));
        period("2026-11", "REGULAR", LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30));
        period("2026-12", "REGULAR", LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31));
        nile = party("NILE", "PROVIDER");
        UUID bank = party("BANK-PCB", "BANK");
        db.sql("""
                        insert into banking.money_account (id, tenant_id, entity_id, code, kind, name, bank_party_id,
                                                           bank_name, currency, ledger_account_id, opening_date)
                        values (:id, :t, :e, 'PCB-EGP', 'BANK', 'PCB current', :bank, 'PCB', 'EGP', :ledger, :opening)
                        """).param("id", Ids.newId()).param("t", tenant).param("e", entity).param("bank", bank)
                .param("ledger", accounts.get("1110")).param("opening", LocalDate.of(2026, 11, 1)).update();
        UUID calendar = db.sql("select calendar_id from legal_entity where id = :e").param("e", entity)
                .query(UUID.class).single();
        String terms;
        try (InputStream in = ForecastIT.class.getResourceAsStream("/seed/contracts/NILE.json")) {
            terms = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        db.sql("""
                        insert into settlement.provider_contract (id, tenant_id, entity_id, provider_party_id, kind,
                                                                  version, effective_from, currency, calendar_id, terms)
                        values (:id, :t, :e, :p, 'COURIER', 1, date '2026-08-01', 'EGP', :cal,
                                cast(:terms as jsonb) - 'rateCard')
                        """).param("id", Ids.newId()).param("t", tenant).param("e", entity).param("p", nile)
                .param("cal", calendar).param("terms", terms).update();

        // the bank: 1,000,000.00 opening, VAT of November (output 1,400.00, input 200.00)
        journal("GoLiveApproved", "golive", LocalDate.of(2026, 10, 31),
                List.of(line("1110", 100_000_000), line("3900", -100_000_000)));
        journal("SalesInvoiced", "nov-vat", LocalDate.of(2026, 11, 15),
                List.of(line("1110", 140_000), line("2200", -140_000)));
        journal("BillApproved", "nov-input", LocalDate.of(2026, 11, 16),
                List.of(line("1400", 20_000), line("1110", -20_000)));

        // 40 closed NILE shipments (history: 3..6 business days to the statement) and 20 open ones
        LocalDate opened = LocalDate.of(2026, 9, 1);
        for (int i = 0; i < 40; i++) {
            LocalDate on = opened.plusDays(i * 2L);
            openItem("1200", "SHIPMENT:NE%05d".formatted(i), 10_000, on, on.plusDays(5 + i % 3), nile);
        }
        for (int i = 0; i < 20; i++) {
            openItem("1200", "SHIPMENT:NO%05d".formatted(i), 50_000 + i, TODAY.minusDays(i % 3), null, nile);
        }
        // net pay of November still open (credit balance), due on the 3rd of December
        openItem("2430", "PAYROLL:2026-11", -500_000, LocalDate.of(2026, 11, 30), null, null);

        db.sql("""
                        insert into ledger.fx_rate (id, tenant_id, base_currency, quote_currency, rate_date, kind, rate,
                                                    source, created_at)
                        values (:id, :t, 'SAR', 'EGP', :d, 'SPOT', 13.0425, 'FX_MOCK', now())
                        """).param("id", Ids.newId()).param("t", tenant).param("d", TODAY).update();
    }

    void period(String code, String kind, LocalDate start, LocalDate end) {
        UUID id = Ids.newId();
        db.sql("""
                        insert into ledger.fiscal_period (id, tenant_id, entity_id, code, kind, fiscal_year, start_date,
                                                          end_date, created_at)
                        values (:id, :t, :e, :code, :kind, 2026, :start, :end, now())
                        """).param("id", id).param("t", tenant).param("e", entity).param("code", code)
                .param("kind", kind).param("start", start).param("end", end).update();
        periods.put(code, id);
    }

    UUID party(String code, String kind) {
        UUID id = Ids.newId();
        db.sql("insert into party (id, tenant_id, kind, code, name_en, name_ar) values (:id, :t, :k, :c, :c, :c)")
                .param("id", id).param("t", tenant).param("k", kind).param("c", code).update();
        return id;
    }

    record Line(String account, long amount) {
    }

    static Line line(String account, long amount) {
        return new Line(account, amount);
    }

    void journal(String type, String key, LocalDate date, List<Line> lines) {
        clock = clock.plusSeconds(1);
        UUID period = periods.get(date.isBefore(LocalDate.of(2026, 11, 1)) ? "OPENING"
                : "%04d-%02d".formatted(date.getYear(), date.getMonthValue()));
        UUID event = Ids.newId();
        db.sql("""
                        insert into ledger.business_event (id, tenant_id, entity_id, event_type, event_key, document_date,
                                                           source_module, source_type, source_id, payload, status,
                                                           posted_at, created_at)
                        values (:id, :t, :e, :type, :key, :date, 'test', 'fixture', :id, '{}'::jsonb, 'POSTED', :at, :at)
                        """).param("id", event).param("t", tenant).param("e", entity).param("type", type)
                .param("key", type + ":" + key).param("date", date).param("at", Timestamp.from(clock)).update();
        UUID journal = Ids.newId();
        db.sql("""
                        insert into ledger.journal (id, tenant_id, entity_id, period_id, document_date, kind,
                                                    source_module, source_type, source_id, business_event_id,
                                                    generation, description, created_at)
                        values (:id, :t, :e, :period, :date, 'RULE', 'test', 'fixture', :id, :event, 1, :key, :at)
                        """).param("id", journal).param("t", tenant).param("e", entity).param("period", period)
                .param("date", date).param("event", event).param("key", key).param("at", Timestamp.from(clock))
                .update();
        Line a = lines.get(0);
        Line b = lines.get(1);
        db.sql("""
                        insert into ledger.posting (id, tenant_id, entity_id, journal_id, line_no, account_id, txn_currency,
                                                    txn_amount_minor, functional_amount_minor, document_date, period_id,
                                                    created_at)
                        values (:i1, :t, :e, :j, 1, :a1, 'EGP', :m1, :m1, :date, :period, :at),
                               (:i2, :t, :e, :j, 2, :a2, 'EGP', :m2, :m2, :date, :period, :at)
                        """).param("i1", Ids.newId()).param("i2", Ids.newId()).param("t", tenant).param("e", entity)
                .param("j", journal).param("a1", accounts.get(a.account())).param("m1", a.amount())
                .param("a2", accounts.get(b.account())).param("m2", b.amount()).param("date", date)
                .param("period", period).param("at", Timestamp.from(clock)).update();
    }

    void openItem(String account, String key, long amount, LocalDate opened, LocalDate closed, UUID partyId) {
        db.sql("""
                        insert into ledger.open_item (id, tenant_id, entity_id, account_id, item_key, side, currency,
                                                      balance_minor, functional_balance_minor, original_minor, party_id,
                                                      opened_on, last_movement_on, closed_on, posting_count, created_at)
                        values (:id, :t, :e, :a, :k, :side, 'EGP', :b, :b, :o, :p, :opened, coalesce(:closed, :opened),
                                :closed, 1, now())
                        """).param("id", Ids.newId()).param("t", tenant).param("e", entity)
                .param("a", accounts.get(account)).param("k", key).param("side", amount > 0 ? "DEBIT" : "CREDIT")
                .param("b", closed == null ? amount : 0).param("o", amount).param("p", partyId)
                .param("opened", opened).param("closed", closed).update();
    }

    UUID snapshot() {
        UUID run = asSystem(transactions, tenant, s -> forecasts.queueSnapshot(entity, TODAY));
        asSystem(transactions, tenant, s -> {
            forecasts.runJob(run);
            return null;
        });
        return run;
    }

    JsonNode getJson(String path, List<UUID> scope, String... params) throws Exception {
        var request = get(path).with(session(tenant, user, scope, "treasury:read")).header("X-Mizan-Entity", entity);
        for (int i = 0; i < params.length; i += 2) {
            request = request.param(params[i], params[i + 1]);
        }
        String body = mvc.perform(request.accept(MediaType.APPLICATION_JSON)).andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString(StandardCharsets.UTF_8);
        return json.readTree(body);
    }

    @Test
    void lagSamplesResolveTheProviderAndCountBusinessDays() {
        List<Integer> lags = db.sql("""
                        select lag_bd from treasury.v_lag_sample where entity_id = :e and provider_party_id = :p
                        and hop = 'DELIVERY_TO_STATEMENT' order by item_key
                        """).param("e", entity).param("p", nile).query(Integer.class).list();
        assertThat(lags).hasSize(40).allSatisfy(l -> assertThat(l).isBetween(2, 6));
    }

    @Test
    void aSnapshotCompletesWithPayrollAndVatAndIsImmutable() throws Exception {
        UUID run = snapshot();
        UUID again = asSystem(transactions, tenant, s -> forecasts.queueSnapshot(entity, TODAY));
        assertThat(again).isEqualTo(run);
        Map<String, Object> row = db.sql("""
                        select state, jsonb_array_length(weeks) as weeks, snapshot_sha256, inputs -> 'lagModels' as lags
                        from treasury.forecast_run where id = :id
                        """).param("id", run).query().singleRow();
        assertThat(row.get("state")).isEqualTo("COMPLETED");
        assertThat(row.get("weeks")).isEqualTo(13);
        assertThat((String) row.get("snapshot_sha256")).hasSize(64);
        assertThat(String.valueOf(row.get("lags"))).contains("\"HISTORY\"");

        JsonNode forecast = getJson("/api/treasury/forecast", List.of(entity));
        assertThat(forecast.path("run").path("id").asString()).isEqualTo(run.toString());
        JsonNode weeks = forecast.path("weeks");
        assertThat(weeks.size()).isEqualTo(13);
        assertThat(weeks.get(0).path("start").asString()).isEqualTo("2026-12-02");
        assertThat(weeks.get(0).path("end").asString()).isEqualTo("2026-12-05");
        assertThat(weeks.get(12).path("end").asString()).isEqualTo("2027-02-27");
        assertThat(categories(weeks.get(0))).contains("PAYROLL");
        assertThat(categories(weeks.get(4))).contains("VAT"); // 31 Dec, week 5
        long vat = weeks.get(4).path("outflows").path("byCategory").get(0).path("amountMinor").asLong();
        assertThat(vat).isEqualTo(120_000);
        assertThat(forecast.path("runs").get(0).path("inflowP50TotalMinor").asLong()).isPositive();

        // immutable once COMPLETED (MZ008); accuracy may still change
        assertThatThrownBy(() -> db.sql("update treasury.forecast_run set seed = seed + 1 where id = :id")
                .param("id", run).update()).satisfies(e -> assertThat(sqlState(e)).isEqualTo("MZ008"));
        assertThatThrownBy(() -> db.sql("delete from treasury.forecast_run where id = :id").param("id", run).update())
                .satisfies(e -> assertThat(sqlState(e)).isEqualTo("MZ008"));
        assertThat(db.sql("update treasury.forecast_run set accuracy = '{}'::jsonb where id = :id").param("id", run)
                .update()).isEqualTo(1);
    }

    /** M15: a bill in SAR is a SAR amount times the rate; one without a rate is listed, not added as pounds. */
    @Test
    void foreignOutflowsAreConverted() {
        UUID vendor = party("SAR-VENDOR", "SUPPLIER");
        for (String currency : List.of("SAR", "USD")) {
            UUID bill = Ids.newId();
            // one statement: the totals guard compares the header with its lines at commit
            db.sql("""
                            with b as (
                            insert into payables.bill (id, tenant_id, entity_id, number, kind, state, party_id, party_kind,
                                bill_date, received_on, due_date, currency, category, net_minor, total_minor, source,
                                evidence_status, created_by, approved_on)
                            values (:id, :t, :e, :n, 'INVOICE', 'APPROVED', :p, 'SUPPLIER', :d, :d, :d + 10, :c, 'OTHER',
                                    10000, 10000, 'MANUAL', 'NOT_REQUIRED', :u, :d) returning id)
                            insert into payables.bill_line (id, tenant_id, entity_id, bill_id, line_no, description,
                                net_minor, tax_code, vat_rate_bp, vat_minor, vat_treatment, account_id, account_code)
                            select gen_random_uuid(), :t, :e, b.id, 1, 'Line', 10000, 'EG-OUT-OF-SCOPE', 0, 0, 'NONE',
                                   :account, '1110' from b
                            """).param("id", bill).param("account", accounts.get("1110")).param("t", tenant).param("e", entity)
                    .param("n", "BILL-" + currency).param("p", vendor).param("d", TODAY).param("c", currency)
                    .param("u", user).update();
        }
        var loaded = asSystem(transactions, tenant, s -> loader.load(entity, TODAY, "SNAPSHOT", 1L, null));
        db.sql("update payables.bill set state = 'VOIDED' where tenant_id = :t").param("t", tenant).update();
        assertThat(loaded.inputs().outflows()).filteredOn(o -> o.key().startsWith("BILL:"))
                .extracting(o -> o.amountMinor()).containsExactly(130_425L);
        assertThat(loaded.doc().path("fxRates").get(0).path("rate").asString()).startsWith("13.0425");
        assertThat(loaded.doc().path("outflowsWithoutRate").get(0).path("currency").asString()).isEqualTo("USD");
    }

    static List<String> categories(JsonNode week) {
        List<String> out = new java.util.ArrayList<>();
        week.path("outflows").path("byCategory").forEach(c -> out.add(c.path("category").asString()));
        return out;
    }

    @Test
    void theTriggerRefusesInvalidWeeks() {
        UUID id = Ids.newId();
        db.sql("""
                        insert into treasury.forecast_run (id, tenant_id, entity_id, kind, as_of, currency, seed,
                                                           simulations, requested_at, state)
                        values (:id, :t, :e, 'BACKTEST', date '2026-11-01', 'EGP', 1, 2000, now(), 'RUNNING')
                        """).param("id", id).param("t", tenant).param("e", entity).update();
        assertThatThrownBy(() -> db.sql("""
                        update treasury.forecast_run set state = 'COMPLETED', weeks = '[]'::jsonb where id = :id
                        """).param("id", id).update()).satisfies(e -> assertThat(sqlState(e)).isEqualTo("MZ031"));
        assertThatThrownBy(() -> db.sql("update treasury.forecast_run set state = 'QUEUED' where id = :id")
                .param("id", id).update()).satisfies(e -> assertThat(sqlState(e)).isEqualTo("MZ008"));
    }

    @Test
    void theProviderDelayScenarioMovesNileFromWeekTwoToWeekThree() throws Exception {
        snapshot();
        JsonNode forecast = getJson("/api/treasury/forecast", List.of(entity), "delayProviderPartyId", nile.toString(),
                "delayBusinessDays", "5");
        JsonNode scenario = forecast.path("scenario");
        assertThat(scenario.path("providerCode").asString()).isEqualTo("NILE");
        assertThat(nile(scenario.path("varied"), 2)).isLessThan(nile(scenario.path("base"), 2));
        assertThat(nile(scenario.path("varied"), 3)).isGreaterThan(nile(scenario.path("base"), 3));
        assertThat(db.sql("select count(*) from treasury.forecast_run where entity_id = :e and kind = 'SNAPSHOT'")
                .param("e", entity).query(Long.class).single()).isEqualTo(1);

        var bad = get("/api/treasury/forecast").with(session(tenant, user, List.of(entity), "treasury:read"))
                .header("X-Mizan-Entity", entity).param("delayBusinessDays", "5");
        mvc.perform(bad).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("invalid_scenario"));
        var unknown = get("/api/treasury/forecast").with(session(tenant, user, List.of(entity), "treasury:read"))
                .header("X-Mizan-Entity", entity).param("delayProviderPartyId", UUID.randomUUID().toString())
                .param("delayBusinessDays", "5");
        mvc.perform(unknown).andExpect(status().isBadRequest());
        var missing = get("/api/treasury/forecast").with(session(tenant, user, List.of(entity), "treasury:read"))
                .header("X-Mizan-Entity", entity).param("runId", UUID.randomUUID().toString());
        mvc.perform(missing).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("forecast_not_found"));
        var forbidden = get("/api/treasury/forecast").with(session(tenant, user, List.of(entity), "reports:read"))
                .header("X-Mizan-Entity", entity);
        mvc.perform(forbidden).andExpect(status().isForbidden());
    }

    static long nile(JsonNode side, int week) {
        for (JsonNode p : side.path("weeks").get(week - 1).path("inflows").path("byProvider")) {
            if ("NILE".equals(p.path("providerCode").asString())) {
                return p.path("p50Minor").asLong();
            }
        }
        return 0;
    }

    @Test
    void cashPositionAndTheGroupTile() throws Exception {
        JsonNode position = getJson("/api/treasury/cash-position", List.of(entity, other));
        assertThat(position.path("accounts").get(0).path("code").asString()).isEqualTo("PCB-EGP");
        assertThat(position.path("totalBookMinor").asLong()).isEqualTo(100_120_000);
        JsonNode group = position.path("group");
        assertThat(group.path("currency").asString()).isEqualTo("EGP");
        assertThat(group.path("eliminations").asString()).isEqualTo("NONE");
        JsonNode sa = group.path("entities").get(1);
        assertThat(sa.path("code").asString()).isEqualTo("SA01");
        assertThat(sa.path("rateSource").asString()).isEqualTo("FX_MOCK");
        assertThat(sa.path("rateDate").asString()).isEqualTo("2026-12-02");
        assertThat(group.path("entities").get(0).path("rateSource").asString()).isEqualTo("SAME_CURRENCY");
        assertThat(group.path("totalMinor").asLong()).isEqualTo(100_120_000);
        assertThat(group.path("missingRates").size()).isZero();
    }

    @Test
    void anotherEntitySeesNoRuns() {
        snapshot();
        long visible = inScope(transactions, tenant, PrincipalKind.STAFF, List.of(other),
                s -> jdbc.sql("select count(*) from treasury.forecast_run").query(Long.class).single());
        assertThat(visible).isZero();
        long own = inScope(transactions, tenant, PrincipalKind.STAFF, List.of(entity),
                s -> jdbc.sql("select count(*) from treasury.forecast_run where kind = 'SNAPSHOT'")
                        .query(Long.class).single());
        assertThat(own).isEqualTo(1);
    }
}
