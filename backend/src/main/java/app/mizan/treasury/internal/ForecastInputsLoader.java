package app.mizan.treasury.internal;

import app.mizan.platform.calendar.BusinessCalendar;
import app.mizan.platform.calendar.CalendarRules;
import app.mizan.platform.money.Currencies;
import app.mizan.treasury.internal.ForecastEngine.LagModel;
import app.mizan.treasury.internal.ForecastEngine.OpenItem;
import app.mizan.treasury.internal.ForecastEngine.Outflow;
import app.mizan.treasury.internal.ForecastEngine.Schedule;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Array;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Loads the forecast inputs of r2c 5.5 steps 2-4 and 7 through other modules' views and functions (runtime SQL; the
 * R2a/R2b cash-expectation views are read only when they exist, D19).
 */
@Component
public class ForecastInputsLoader {

    static final List<String> PREFIXES = List.of("SHIPMENT", "REMIT", "PAYOUT", "WALLET", "PSPTX", "RESERVE",
            "PROVIDER_AP");
    static final int SIMULATIONS = 2000;
    static final int HISTORY_MIN = 30;

    /** What the engine needs plus the {@code inputs} document of the run. */
    public record Loaded(ForecastEngine.Inputs inputs, String entityCode, String currency, ObjectNode doc) {
    }

    record EntityRow(String code, String currency, String countryPack, JsonNode settings) {
    }

    private final JdbcClient jdbc;
    private final BusinessCalendar calendars;
    private final JsonMapper json;

    ForecastInputsLoader(JdbcClient jdbc, BusinessCalendar calendars, JsonMapper json) {
        this.jdbc = jdbc;
        this.calendars = calendars;
        this.json = json;
    }

    EntityRow entity(UUID entityId) {
        return jdbc.sql("select code, functional_currency, country_pack, settings::text from legal_entity where id = :e")
                .param("e", entityId)
                .query((rs, n) -> new EntityRow(rs.getString(1), rs.getString(2), rs.getString(3),
                        rs.getString(4) == null ? json.createObjectNode() : json.readTree(rs.getString(4))))
                .single();
    }

    /**
     * @param kind SNAPSHOT, LIVE (current open items, outflows) or BACKTEST (open items rebuilt as of the date,
     *             inflows only)
     */
    public Loaded load(UUID entityId, LocalDate asOf, String kind, long seed, ForecastEngine.Scenario scenario) {
        EntityRow entity = entity(entityId);
        CalendarRules calendar = calendars.forEntity(entityId);
        ObjectNode doc = json.createObjectNode();
        doc.put("asOf", asOf.toString());
        doc.put("entityId", entityId.toString());
        doc.put("currency", entity.currency());
        doc.put("kind", kind);
        doc.put("simulations", SIMULATIONS);
        doc.put("seed", seed);

        // 2. opening = book balance of every money account
        ArrayNode opening = doc.putArray("opening");
        long openingMinor = 0;
        for (Object[] row : jdbc.sql("""
                        select m.id, m.code, coalesce(b.balance_minor, 0)
                        from banking.v_money_account m
                        left join ledger.fn_account_balances(:e, :asOf) b on b.account_id = m.ledger_account_id
                        where m.entity_id = :e
                        order by m.code
                        """).param("e", entityId).param("asOf", asOf)
                .query((rs, n) -> new Object[] {rs.getObject(1, UUID.class), rs.getString(2), rs.getLong(3)}).list()) {
            ObjectNode o = opening.addObject();
            o.put("moneyAccountId", row[0].toString());
            o.put("code", (String) row[1]);
            o.put("bookMinor", (long) row[2]);
            openingMinor += (long) row[2];
        }

        // contracts in force: provider kind, contract lags, payout schedule
        Map<UUID, String> providerKind = new HashMap<>();
        Map<UUID, int[]> contractLag = new HashMap<>();
        Map<UUID, Integer> handOver = new HashMap<>();
        jdbc.sql("""
                        select distinct on (t.provider_party_id) t.provider_party_id, t.provider_kind, t.expected_lag_bd,
                               t.grace_bd, (t.terms ->> 'carrierHandOverLagBd')::int
                        from settlement.v_contract_terms t
                        where t.entity_id = :e and t.effective_from <= :asOf
                        order by t.provider_party_id, t.version desc
                        """).param("e", entityId).param("asOf", asOf)
                .query(rs -> {
                    UUID p = rs.getObject(1, UUID.class);
                    providerKind.put(p, rs.getString(2));
                    int expected = rs.getInt(3);
                    if (!rs.wasNull()) {
                        contractLag.put(p, new int[] {expected, expected + Math.max(0, rs.getInt(4))});
                    }
                    int h = rs.getInt(5);
                    if (!rs.wasNull()) {
                        handOver.put(p, h);
                    }
                });
        Map<UUID, Schedule> schedules = new LinkedHashMap<>();
        ArrayNode scheduleDoc = doc.putArray("schedules");
        jdbc.sql("""
                        select distinct on (s.provider_party_id) s.provider_party_id, s.payout_cycle, s.payout_days,
                               s.reserve_hold_weeks
                        from settlement.v_contract_schedule s
                        where s.entity_id = :e and s.effective_from <= :asOf
                        order by s.provider_party_id, s.version desc
                        """).param("e", entityId).param("asOf", asOf)
                .query(rs -> {
                    UUID p = rs.getObject(1, UUID.class);
                    Set<DayOfWeek> days = EnumSet.noneOf(DayOfWeek.class);
                    Array array = rs.getArray(3);
                    List<String> names = new ArrayList<>();
                    if (array != null) {
                        for (Object d : (Object[]) array.getArray()) {
                            DayOfWeek day = dayOf(String.valueOf(d));
                            if (day != null) {
                                days.add(day);
                                names.add(String.valueOf(d));
                            }
                        }
                    }
                    int hold = rs.getInt(4);
                    schedules.put(p, new Schedule(p, rs.getString(2), days, rs.wasNull() ? 0 : hold));
                    ObjectNode o = scheduleDoc.addObject();
                    o.put("providerPartyId", p.toString());
                    o.put("payoutCycle", rs.getString(2));
                    ArrayNode d = o.putArray("payoutDays");
                    names.forEach(d::add);
                });

        // 3. open items of the cash pipeline
        String source = "BACKTEST".equals(kind)
                ? """
                  select o.item_key, o.key_prefix, o.party_id, o.balance_minor, o.opened_on
                  from ledger.fn_open_items_as_of(:e, :asOf) o
                  where o.balance_minor <> 0 and o.key_prefix in (:prefixes)
                  """
                : """
                  select o.item_key, o.key_prefix, o.party_id, o.functional_balance_minor, o.opened_on
                  from ledger.v_open_item o
                  where o.entity_id = :e and o.closed_on is null and o.functional_balance_minor <> 0
                    and o.key_prefix in (:prefixes)
                  """;
        List<OpenItem> items = jdbc.sql("""
                        select i.item_key, i.key_prefix, coalesce(i.party_id, s.provider_party_id, pc.id) as provider,
                               i.balance, i.opened_on
                        from (%s) as i (item_key, key_prefix, party_id, balance, opened_on)
                        left join lateral (select sh.provider_party_id from commerce.v_shipment sh
                                           where i.party_id is null and i.key_prefix = 'SHIPMENT'
                                             and sh.entity_id = :e and sh.open_item_key = i.item_key limit 1) s on true
                        left join party pc on i.party_id is null and i.key_prefix <> 'SHIPMENT'
                                          and pc.code = split_part(i.item_key, ':', 2)
                        order by i.item_key
                        """.formatted(source)).param("e", entityId).param("asOf", asOf).param("prefixes", PREFIXES)
                .query((rs, n) -> new OpenItem(rs.getString(1), rs.getString(2), rs.getObject(3, UUID.class), null,
                        null, rs.getLong(4), rs.getObject(5, LocalDate.class)))
                .list();
        Map<UUID, String> codes = new HashMap<>();
        Set<UUID> providers = new HashSet<>();
        items.forEach(i -> {
            if (i.providerPartyId() != null) {
                providers.add(i.providerPartyId());
            }
        });
        providers.addAll(providerKind.keySet());
        if (!providers.isEmpty()) {
            jdbc.sql("select id, code from party where id in (:ids)").param("ids", providers)
                    .query(rs -> {
                        codes.put(rs.getObject(1, UUID.class), rs.getString(2));
                    });
        }
        List<OpenItem> resolved = new ArrayList<>(items.size());
        for (OpenItem i : items) {
            UUID p = i.providerPartyId();
            resolved.add(new OpenItem(i.key(), i.prefix(), p, p == null ? null : codes.get(p),
                    p == null ? null : providerKind.get(p), i.amountMinor(), i.openedOn()));
        }

        // 4. lag models: HISTORY with >= 30 samples, else CONTRACT
        Map<String, List<Integer>> samples = new TreeMap<>();
        jdbc.sql("""
                        select provider_party_id, hop, lag_bd from treasury.v_lag_sample
                        where entity_id = :e and provider_party_id is not null and closed_on <= :asOf
                          and opened_on > :asOf - 365 and lag_bd >= 0
                        """).param("e", entityId).param("asOf", asOf)
                .query(rs -> {
                    samples.computeIfAbsent(ForecastEngine.lagKey(rs.getObject(1, UUID.class), rs.getString(2)),
                            k -> new ArrayList<>()).add(rs.getInt(3));
                });
        Map<String, LagModel> lags = new LinkedHashMap<>();
        for (UUID p : providers) {
            for (String hop : List.of(ForecastEngine.D2S, ForecastEngine.S2B, ForecastEngine.P2B)) {
                String key = ForecastEngine.lagKey(p, hop);
                List<Integer> history = samples.get(key);
                if (history != null && history.size() >= HISTORY_MIN) {
                    lags.put(key, new LagModel(p, hop, "HISTORY", history.stream().mapToInt(x -> x).sorted().toArray()));
                    continue;
                }
                int[] contract = contractLag.get(p);
                int[] range = switch (hop) {
                    case ForecastEngine.D2S -> handOver.containsKey(p)
                            ? new int[] {handOver.get(p), handOver.get(p) + (contract == null ? 1 : contract[1] - contract[0])}
                            : contract;
                    case ForecastEngine.S2B -> contract == null ? null : new int[] {1, 1 + contract[1] - contract[0]};
                    default -> contract == null ? null : new int[] {1, 1};
                };
                if (range != null) {
                    int[] values = new int[range[1] - range[0] + 1];
                    for (int v = 0; v < values.length; v++) {
                        values[v] = range[0] + v;
                    }
                    lags.put(key, new LagModel(p, hop, "CONTRACT", values));
                }
            }
        }
        ArrayNode lagDoc = doc.putArray("lagModels");
        lags.values().forEach(m -> {
            ObjectNode o = lagDoc.addObject();
            o.put("providerPartyId", m.providerPartyId().toString());
            o.put("providerCode", codes.get(m.providerPartyId()));
            o.put("hop", m.hop());
            o.put("source", m.source());
            o.put("sampleSize", m.samples().length);
            o.put("p10Bd", m.p(1));
            o.put("p50Bd", m.p(5));
            o.put("p90Bd", m.p(9));
            o.put("maxBd", m.samples()[m.samples().length - 1]);
        });

        // 7. outflows (current state: not for backtests)
        List<Outflow> outflows = new ArrayList<>();
        ArrayNode sourcesDoc = doc.putArray("expectationSources");
        ArrayNode estimatesDoc = doc.putArray("estimates");
        ArrayNode ratesDoc = doc.putArray("fxRates");
        ArrayNode unconverted = doc.putArray("outflowsWithoutRate");
        Map<String, Optional<BigDecimal>> rates = new HashMap<>();
        if ("BACKTEST".equals(kind)) {
            doc.put("outflowBasis", "NONE_BACKTEST_INFLOWS_ONLY");
        } else {
            LocalDate horizonEnd = ForecastEngine.weeks(asOf).getLast().end();
            Set<String> published = new HashSet<>();
            Set<String> payablesRefs = new HashSet<>();
            for (String relation : List.of("payables.v_cash_expectation", "tax.v_cash_expectation")) {
                Boolean exists = jdbc.sql("select to_regclass(:r) is not null").param("r", relation)
                        .query(Boolean.class).single();
                if (!Boolean.TRUE.equals(exists)) {
                    continue;
                }
                boolean tax = relation.startsWith("tax.");
                record Expected(Outflow row, String currency) {
                }
                List<Expected> rows = jdbc.sql("""
                                select expectation_key, category, due_date, amount_minor, reference, currency
                                from %s
                                where entity_id = :e and direction = 'OUT' and amount_minor > 0 and due_date is not null
                                order by expectation_key
                                """.formatted(relation)).param("e", entityId)
                        .query((rs, n) -> new Expected(new Outflow(rs.getString(1), rs.getString(2),
                                rs.getObject(3, LocalDate.class), rs.getLong(4), rs.getString(5), "EXPECTATION"),
                                rs.getString(6)))
                        .list();
                int kept = 0;
                for (Expected expected : rows) {
                    Outflow row = expected.row();
                    published.add(row.key());
                    if (row.reference() != null) {
                        published.add(row.reference());
                    }
                    if (tax && row.reference() != null && payablesRefs.contains(row.reference())) {
                        continue; // the payables row wins (integration 4.5)
                    }
                    if (!tax && row.reference() != null) {
                        payablesRefs.add(row.reference());
                    }
                    if (expected.currency() != null && !expected.currency().equals(entity.currency())) {
                        BigDecimal rate = rates.computeIfAbsent(expected.currency(),
                                c -> rate(c, entity.currency(), asOf, ratesDoc)).orElse(null);
                        if (rate == null) {
                            // an amount without a rate has no place in a sum of the functional currency
                            unconverted.addObject().put("key", row.key()).put("amountMinor", row.amountMinor())
                                    .put("currency", expected.currency());
                            continue;
                        }
                        row = new Outflow(row.key(), row.category(), row.dueDate(), BigDecimal.valueOf(row.amountMinor())
                                .multiply(rate).scaleByPowerOfTen(Currencies.minorUnits(entity.currency())
                                        - Currencies.minorUnits(expected.currency()))
                                .setScale(0, RoundingMode.HALF_UP).longValueExact(), row.reference(), row.source());
                    }
                    outflows.add(row);
                    kept++;
                }
                ObjectNode s = sourcesDoc.addObject();
                s.put("relation", relation);
                s.put("rows", kept);
            }
            for (Outflow estimate : vatEstimates(entityId, entity, calendar, asOf, horizonEnd, published)) {
                outflows.add(estimate);
                estimateDoc(estimatesDoc, estimate, "LEDGER_VAT_BALANCE");
            }
            for (Outflow estimate : payrollEstimates(entityId, entity, calendar, published)) {
                outflows.add(estimate);
                estimateDoc(estimatesDoc, estimate, "LEDGER_PAYROLL_OPEN_ITEM");
            }
        }
        ForecastEngine.Inputs inputs = new ForecastEngine.Inputs(asOf, calendar, seed, SIMULATIONS, openingMinor,
                resolved, lags, schedules, outflows, scenario);
        return new Loaded(inputs, entity.code(), entity.currency(), doc);
    }

    /** The latest SPOT rate on or before {@code asOf}, noted in the run's inputs. */
    private Optional<BigDecimal> rate(String currency, String functional, LocalDate asOf, ArrayNode ratesDoc) {
        return jdbc.sql("""
                        select rate, rate_date, source from ledger.v_fx_rate
                        where kind = 'SPOT' and base_currency = :b and quote_currency = :q and rate_date <= :d
                        order by rate_date desc limit 1
                        """).param("b", currency).param("q", functional).param("d", asOf)
                .query((rs, n) -> {
                    ratesDoc.addObject().put("from", currency).put("to", functional)
                            .put("rate", rs.getBigDecimal(1).toPlainString()).put("rateDate", rs.getString(2))
                            .put("source", rs.getString(3));
                    return rs.getBigDecimal(1);
                }).optional();
    }

    private static void estimateDoc(ArrayNode estimates, Outflow estimate, String basis) {
        ObjectNode o = estimates.addObject();
        o.put("key", estimate.key());
        o.put("category", estimate.category());
        o.put("amountMinor", estimate.amountMinor());
        o.put("dueDate", estimate.dueDate().toString());
        o.put("basis", basis);
    }

    static DayOfWeek dayOf(String name) {
        return switch (name == null ? "" : name.toUpperCase()) {
            case "MON", "MONDAY" -> DayOfWeek.MONDAY;
            case "TUE", "TUESDAY" -> DayOfWeek.TUESDAY;
            case "WED", "WEDNESDAY" -> DayOfWeek.WEDNESDAY;
            case "THU", "THURSDAY" -> DayOfWeek.THURSDAY;
            case "FRI", "FRIDAY" -> DayOfWeek.FRIDAY;
            case "SAT", "SATURDAY" -> DayOfWeek.SATURDAY;
            case "SUN", "SUNDAY" -> DayOfWeek.SUNDAY;
            default -> null;
        };
    }

    /**
     * Treasury's own VAT estimate (r2c 5.5 step 7) for every VAT period without a published row under its key and with
     * a due date inside the horizon: minus the sum of OUTPUT_VAT and INPUT_VAT postings dated in the period.
     */
    List<Outflow> vatEstimates(UUID entityId, EntityRow entity, CalendarRules calendar, LocalDate asOf,
            LocalDate horizonEnd, Set<String> published) {
        boolean ksa = "KSA".equals(entity.countryPack());
        JsonNode rule = dueRules(ksa ? "ksa" : "eg").path("vat");
        int months = "QUARTER".equals(rule.path("period").asString("MONTH")) ? 3 : 1;
        int dueAfter = rule.path("dueMonthsAfterPeriodEnd").asInt(1);
        List<Outflow> out = new ArrayList<>();
        YearMonth start = YearMonth.from(asOf).minusMonths(12);
        if (months == 3) {
            start = YearMonth.of(start.getYear(), ((start.getMonthValue() - 1) / 3) * 3 + 1);
        }
        for (YearMonth period = start; !period.atDay(1).isAfter(horizonEnd); period = period.plusMonths(months)) {
            LocalDate from = period.atDay(1);
            LocalDate to = period.plusMonths(months - 1L).atEndOfMonth();
            LocalDate due = period.plusMonths(months - 1L + dueAfter).atEndOfMonth();
            while (!calendar.isBusinessDay(due)) {
                due = due.minusDays(1);
            }
            if (due.isBefore(asOf) || due.isAfter(horizonEnd)) {
                continue;
            }
            String code = months == 3 ? "%d-Q%d".formatted(period.getYear(), (period.getMonthValue() - 1) / 3 + 1)
                    : period.toString();
            String key = "VAT:" + entity.code() + ":" + code;
            if (published.contains(key)) {
                continue;
            }
            long amount = -jdbc.sql("""
                            select coalesce(sum(p.functional_amount_minor), 0)
                            from ledger.v_posting p
                            join ledger.v_account a on a.id = p.account_id
                            where p.entity_id = :e and a.system_key in ('OUTPUT_VAT', 'INPUT_VAT')
                              and p.document_date between :from and :to
                            """).param("e", entityId).param("from", from).param("to", to)
                    .query(Long.class).single();
            if (amount > 0) {
                out.add(new Outflow(key, "VAT", due, amount, "TAX:" + code, "ESTIMATE"));
            }
        }
        return out;
    }

    /**
     * Payroll outflows not yet published by payables (net pay {@code PAYROLL:}, social insurance {@code SI:}, salary
     * tax {@code SALTAX:} open credit items): net pay on {@code payables.payrollPayDay} (default 3), the others on
     * {@code payables.payrollTaxDueDay} (default 15) of the month after the period; the published row wins.
     */
    List<Outflow> payrollEstimates(UUID entityId, EntityRow entity, CalendarRules calendar, Set<String> published) {
        int payDay = entity.settings().path("payables").path("payrollPayDay").asInt(3);
        int taxDay = entity.settings().path("payables").path("payrollTaxDueDay").asInt(15);
        List<Outflow> out = new ArrayList<>();
        jdbc.sql("""
                        select o.item_key, o.key_prefix, -o.functional_balance_minor
                        from ledger.v_open_item o
                        where o.entity_id = :e and o.closed_on is null and o.key_prefix in ('PAYROLL', 'SI', 'SALTAX')
                          and o.functional_balance_minor < 0
                        order by o.item_key
                        """).param("e", entityId)
                .query(rs -> {
                    String itemKey = rs.getString(1);
                    String prefix = rs.getString(2);
                    String periodCode = itemKey.substring(itemKey.indexOf(':') + 1);
                    YearMonth period;
                    try {
                        period = YearMonth.parse(periodCode);
                    } catch (RuntimeException e) {
                        return;
                    }
                    String key = prefix.equals("PAYROLL") ? "PAYROLL:" + entity.code() + ":" + periodCode : itemKey;
                    if (published.contains(key) || published.contains(itemKey)) {
                        return;
                    }
                    YearMonth next = period.plusMonths(1);
                    LocalDate due = next.atDay(Math.min(prefix.equals("PAYROLL") ? payDay : taxDay, next.lengthOfMonth()));
                    while (!calendar.isBusinessDay(due)) {
                        due = due.plusDays(1);
                    }
                    out.add(new Outflow(key, "PAYROLL", due, rs.getLong(3), itemKey, "ESTIMATE"));
                });
        return out;
    }

    JsonNode dueRules(String pack) {
        try (InputStream in = ForecastInputsLoader.class.getResourceAsStream("/treasury/due-rules/" + pack + ".json")) {
            return in == null ? json.createObjectNode() : json.readTree(in);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
