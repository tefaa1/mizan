package app.mizan.treasury.web;

import app.mizan.platform.tenancy.EntityScope;
import app.mizan.platform.time.AppClock;
import app.mizan.platform.web.DomainException;
import app.mizan.treasury.internal.ForecastEngine;
import app.mizan.treasury.internal.ForecastJson;
import app.mizan.treasury.internal.ForecastService;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Read side of E1 and E2 (r2c 6.2). */
@Service
class TreasuryReads {

    static final int ITEMS_RETURNED = 500;

    private final JdbcClient jdbc;
    private final AppClock clock;
    private final JsonMapper json;
    private final ForecastService forecasts;

    TreasuryReads(JdbcClient jdbc, AppClock clock, JsonMapper json, ForecastService forecasts) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.json = json;
        this.forecasts = forecasts;
    }

    // --- E1 ---------------------------------------------------------------------------------------------------------

    @Transactional(readOnly = true)
    public CashPosition cashPosition(UUID entityId, LocalDate asOf) {
        LocalDate date = asOf == null ? clock.today() : asOf;
        record Entity(UUID id, String code, String name, String currency) {
        }
        Entity entity = jdbc.sql("select id, code, name_en, functional_currency from legal_entity where id = :e")
                .param("e", entityId)
                .query((rs, n) -> new Entity(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        rs.getString(4)))
                .single();
        List<CashPosition.Account> accounts = jdbc.sql("""
                        select m.id, m.code, m.name, m.kind, m.bank_name, a.code, m.currency,
                               coalesce(b.balance_minor, 0), p.last_closing_balance_minor, p.last_statement_end_date,
                               coalesce(p.unmatched_count, 0), coalesce(p.unmatched_minor, 0)
                        from banking.v_money_account m
                        left join banking.v_money_account_position p on p.money_account_id = m.id
                        left join ledger.v_account a on a.id = m.ledger_account_id
                        left join ledger.fn_account_balances(:e, :d) b on b.account_id = m.ledger_account_id
                        where m.entity_id = :e
                        order by m.code
                        """).param("e", entityId).param("d", date)
                .query((rs, n) -> {
                    long book = rs.getLong(8);
                    Long closing = (Long) rs.getObject(9);
                    return new CashPosition.Account(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                            rs.getString(4), rs.getString(5), rs.getString(6), rs.getString(7), book, closing,
                            rs.getObject(10, LocalDate.class), rs.getLong(11), rs.getLong(12),
                            closing == null ? null : book - closing);
                })
                .list();
        long total = accounts.stream().mapToLong(CashPosition.Account::bookMinor).sum();
        return new CashPosition(date, entity.currency(), total, accounts, List.of(), List.of(), entity.id(),
                entity.code(), total, group(clock.today()));
    }

    CashPosition.Group group(LocalDate today) {
        record Row(UUID id, String code, String name, String currency, boolean primary) {
        }
        List<UUID> scope = EntityScope.current();
        UUID primaryId = jdbc.sql("select t.primary_entity_id from tenant t join legal_entity e on e.tenant_id = t.id "
                        + "where e.id = any(cast(:ids as uuid[])) limit 1")
                .param("ids", scope.toArray(new UUID[0])).query(UUID.class).optional().orElse(null);
        List<Row> rows = jdbc.sql("""
                        select id, code, name_en, functional_currency from legal_entity
                        where id = any(cast(:ids as uuid[])) order by code
                        """).param("ids", scope.toArray(new UUID[0]))
                .query((rs, n) -> new Row(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getObject(1, UUID.class).equals(primaryId)))
                .list();
        String groupCurrency = primaryId == null ? (rows.isEmpty() ? null : rows.getFirst().currency())
                : jdbc.sql("select functional_currency from legal_entity where id = :e").param("e", primaryId)
                        .query(String.class).optional().orElse(rows.isEmpty() ? null : rows.getFirst().currency());
        List<CashPosition.GroupEntity> entities = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        long total = 0;
        for (Row row : rows) {
            long cash = jdbc.sql("""
                            select coalesce(sum(b.balance_minor), 0)
                            from banking.v_money_account m
                            join ledger.fn_account_balances(:e, :d) b on b.account_id = m.ledger_account_id
                            where m.entity_id = :e
                            """).param("e", row.id()).param("d", today).query(Long.class).single();
            BigDecimal rate;
            LocalDate rateDate;
            String source;
            if (row.currency().equals(groupCurrency)) {
                rate = BigDecimal.ONE;
                rateDate = today;
                source = "SAME_CURRENCY";
            } else {
                record Rate(BigDecimal rate, LocalDate date, String source) {
                }
                Optional<Rate> found = jdbc.sql("""
                                select rate, rate_date, source from ledger.v_fx_rate
                                where kind = 'SPOT' and base_currency = :b and quote_currency = :q and rate_date <= :d
                                order by rate_date desc limit 1
                                """).param("b", row.currency()).param("q", groupCurrency).param("d", today)
                        .query((rs, n) -> new Rate(rs.getBigDecimal(1), rs.getObject(2, LocalDate.class),
                                rs.getString(3)))
                        .optional();
                rate = found.map(Rate::rate).orElse(null);
                rateDate = found.map(Rate::date).orElse(null);
                source = found.map(Rate::source).orElse(null);
            }
            Long converted = null;
            if (rate == null) {
                missing.add(row.code());
            } else {
                // both currencies of the portfolio have 2 decimals; the general case scales by the minor units
                int scale = app.mizan.platform.money.Currencies.minorUnits(groupCurrency)
                        - app.mizan.platform.money.Currencies.minorUnits(row.currency());
                converted = BigDecimal.valueOf(cash).multiply(rate).movePointRight(scale)
                        .setScale(0, RoundingMode.HALF_UP).longValueExact();
                total += converted;
            }
            entities.add(new CashPosition.GroupEntity(row.id(), row.code(), row.name(), row.currency(), cash, rate,
                    rateDate, source, converted, row.primary()));
        }
        return new CashPosition.Group(groupCurrency, total, "NONE", entities, missing);
    }

    // --- E2 ---------------------------------------------------------------------------------------------------------

    @Transactional(readOnly = true)
    public Forecast forecast(UUID entityId, UUID runId, UUID delayProvider, Integer delayDays) {
        if ((delayProvider == null) != (delayDays == null)) {
            throw invalidScenario("delayProviderPartyId and delayBusinessDays go together");
        }
        if (delayDays != null && (delayDays < 1 || delayDays > 20)) {
            throw invalidScenario("delayBusinessDays must be between 1 and 20");
        }
        Forecast.Run run = run(entityId, runId).orElseThrow(() -> new DomainException("forecast_not_found",
                runId == null ? "No forecast snapshot yet" : "Unknown forecast run", HttpStatus.NOT_FOUND));
        Forecast.Scenario scenario = null;
        if (delayProvider != null) {
            String code = jdbc.sql("""
                            select p.code from settlement.v_contract_terms t join party p on p.id = t.provider_party_id
                            where t.entity_id = :e and t.provider_party_id = :p limit 1
                            """).param("e", entityId).param("p", delayProvider).query(String.class).optional()
                    .orElseThrow(() -> invalidScenario("The provider has no contract with this entity"));
            LocalDate today = clock.today();
            long seed = ForecastService.seed(entityId, today, "LIVE",
                    ForecastService.scenarioJson(delayProvider, delayDays));
            List<ForecastJson.Week> base = forecasts.compute(entityId, today, "LIVE", seed, null).result().weeks();
            List<ForecastJson.Week> varied = forecasts.compute(entityId, today, "LIVE", seed,
                    new ForecastEngine.Scenario(delayProvider, delayDays)).result().weeks();
            scenario = new Forecast.Scenario("PROVIDER_DELAY", delayProvider, code, delayDays, today,
                    new Forecast.ScenarioWeeks(base), new Forecast.ScenarioWeeks(varied), seed);
        }
        return new Forecast(run.id(), run.kind(), run.asOf(), run.currency(), run.state(), run.weeks(), run.items(),
                run.accuracy(), scenario, run, runs(entityId));
    }

    private static DomainException invalidScenario(String message) {
        return new DomainException("invalid_scenario", message, HttpStatus.BAD_REQUEST);
    }

    Optional<Forecast.Run> run(UUID entityId, UUID runId) {
        String where = runId == null
                ? "entity_id = :e and kind = 'SNAPSHOT' and state = 'COMPLETED' order by as_of desc limit 1"
                : "entity_id = :e and id = :id";
        var spec = jdbc.sql("""
                select id, kind, as_of, state, currency, completed_at, snapshot_sha256, inputs::text, weeks::text,
                       items::text, accuracy::text
                from treasury.forecast_run where
                """ + where).param("e", entityId);
        if (runId != null) {
            spec = spec.param("id", runId);
        }
        return spec.query((rs, n) -> {
            List<ForecastJson.Item> items = rs.getString(10) == null ? List.of()
                    : List.of(json.readValue(rs.getString(10), ForecastJson.Item[].class));
            JsonNode inputs = rs.getString(8) == null ? null : json.readTree(rs.getString(8));
            boolean truncated = items.size() > ITEMS_RETURNED
                    || inputs != null && inputs.path("itemsTruncated").asBoolean(false);
            java.sql.Timestamp completed = rs.getTimestamp(6);
            return new Forecast.Run(rs.getObject(1, UUID.class), rs.getString(2), rs.getObject(3, LocalDate.class),
                    rs.getString(4), rs.getString(5), completed == null ? null : completed.toInstant(),
                    rs.getString(7), inputs,
                    rs.getString(9) == null ? List.of()
                            : List.of(json.readValue(rs.getString(9), ForecastJson.Week[].class)),
                    items.size() > ITEMS_RETURNED ? items.subList(0, ITEMS_RETURNED) : items, truncated,
                    rs.getString(11) == null ? null : json.readValue(rs.getString(11), ForecastJson.Accuracy.class));
        }).optional();
    }

    List<Forecast.RunSummary> runs(UUID entityId) {
        return jdbc.sql("""
                        select v.id, v.kind, v.as_of, v.state, v.inflow_p50_total_minor, v.outflow_total_minor,
                               v.closing_p50_week13_minor, v.overdue_minor, v.wape_bp,
                               (r.accuracy ->> 'coverageBp')::int, v.weeks_scored, r.accuracy ->> 'label'
                        from treasury.v_forecast_run v
                        join treasury.forecast_run r on r.id = v.id
                        where v.entity_id = :e
                          and (v.kind = 'BACKTEST' or v.id in (select s.id from treasury.forecast_run s
                                                              where s.entity_id = :e and s.kind = 'SNAPSHOT'
                                                              order by s.as_of desc limit 30))
                        order by v.as_of desc, v.kind desc
                        """).param("e", entityId)
                .query((rs, n) -> new Forecast.RunSummary(rs.getObject(1, UUID.class), rs.getString(2),
                        rs.getObject(3, LocalDate.class), rs.getString(4), (Long) rs.getObject(5),
                        (Long) rs.getObject(6), (Long) rs.getObject(7), (Long) rs.getObject(8),
                        (Integer) rs.getObject(9), (Integer) rs.getObject(10), (Integer) rs.getObject(11),
                        rs.getString(12)))
                .list();
    }
}
