package app.mizan.profitability.internal;

import app.mizan.platform.web.DomainException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Read side of profitability (docs/spec/r2c.md 6.2 E3, E4). E3's SQL is built from a whitelist of dimension columns
 * only; every value is a bind parameter.
 */
@Service
public class MarginQueries {

    /** Dimension name -> column of the inner select. */
    static final Map<String, String> DIMENSIONS = new LinkedHashMap<>();

    static {
        DIMENSIONS.put("channel", "channel");
        DIMENSIONS.put("provider", "provider_party_id");
        DIMENSIONS.put("carrier", "carrier_party_id");
        DIMENSIONS.put("sku", "sku");
        DIMENSIONS.put("region", "region");
        DIMENSIONS.put("paymentMethod", "payment_method");
        DIMENSIONS.put("paymentClass", "payment_class");
        DIMENSIONS.put("outcome", "outcome");
        DIMENSIONS.put("month", "month_key");
    }

    /** Component -> measure name. */
    static final Map<String, String> MEASURES = new LinkedHashMap<>();

    static {
        for (String c : OrderMarginCalculator.COMPONENTS) {
            MEASURES.put(c, camel(c) + "Minor");
        }
    }

    static final int ROW_CAP = 2000;
    static final Set<String> PROVENANCES = Set.of("ACTUAL", "ESTIMATED", "ALLOCATED");
    static final Set<String> OUTCOMES = Set.of("PENDING", "DELIVERED", "PARTIAL", "EXCHANGE", "RTO", "LOST",
            "CANCELLED");

    private final JdbcClient jdbc;
    private final JsonMapper json;

    MarginQueries(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public record CubeRequest(LocalDate from, LocalDate to, String dateBasis, List<String> dims, String mode,
            List<String> provenance, List<String> outcome, String channel, UUID providerPartyId, String sku,
            String paymentClass) {
    }

    public record Cube(String currency, LocalDate from, LocalDate to, String dateBasis, List<String> dims, String mode,
            List<Map<String, Object>> rows, Map<String, Object> totals, int rowCap, boolean truncated) {
    }

    static String camel(String component) {
        StringBuilder out = new StringBuilder();
        boolean upper = false;
        for (char ch : component.toLowerCase().toCharArray()) {
            if (ch == '_') {
                upper = true;
            } else {
                out.append(upper ? Character.toUpperCase(ch) : ch);
                upper = false;
            }
        }
        return out.toString();
    }

    /** Validates E3's parameters: 400 invalid_range / invalid_dimension. */
    static void validate(CubeRequest r) {
        if (r.from() == null || r.to() == null || r.to().isBefore(r.from())
                || ChronoUnit.DAYS.between(r.from(), r.to()) > 365) {
            throw DomainException.badRequest("invalid_range",
                    "from and to are required, from <= to, at most 366 days.");
        }
        if (r.dims() == null || r.dims().isEmpty() || r.dims().size() > 3
                || !DIMENSIONS.keySet().containsAll(r.dims()) || new HashSet<>(r.dims()).size() != r.dims().size()) {
            throw DomainException.badRequest("invalid_dimension",
                    "dims must be 1 to 3 distinct values of " + DIMENSIONS.keySet() + ".");
        }
        if (!Set.of("GROUP", "ROLLUP", "CUBE").contains(r.mode()) || !Set.of("ORDER", "OUTCOME").contains(r.dateBasis())
                || !PROVENANCES.containsAll(r.provenance()) || !OUTCOMES.containsAll(r.outcome())) {
            throw DomainException.badRequest("invalid_dimension",
                    "mode GROUP/ROLLUP/CUBE, dateBasis ORDER/OUTCOME, provenance and outcome from their lists.");
        }
    }

    @Transactional(readOnly = true)
    public Cube cube(UUID entity, String currency, CubeRequest r) {
        validate(r);
        String dateCol = "OUTCOME".equals(r.dateBasis()) ? "outcome_date" : "order_date";
        StringBuilder where = new StringBuilder("entity_id = :e and " + dateCol + " between :f and :t");
        Map<String, Object> params = new HashMap<>();
        params.put("e", entity);
        params.put("f", r.from());
        params.put("t", r.to());
        if (!r.provenance().isEmpty()) {
            where.append(" and provenance in (:prov)");
            params.put("prov", r.provenance());
        }
        if (!r.outcome().isEmpty()) {
            where.append(" and outcome in (:outc)");
            params.put("outc", r.outcome());
        }
        if (r.channel() != null) {
            where.append(" and channel = :ch");
            params.put("ch", r.channel());
        }
        if (r.providerPartyId() != null) {
            where.append(" and provider_party_id = :pp");
            params.put("pp", r.providerPartyId());
        }
        if (r.sku() != null) {
            where.append(" and sku = :sku");
            params.put("sku", r.sku());
        }
        if (r.paymentClass() != null) {
            where.append(" and payment_class = :pc");
            params.put("pc", r.paymentClass());
        }
        List<String> cols = r.dims().stream().map(DIMENSIONS::get).toList();
        String colList = String.join(", ", cols);
        String grouping = switch (r.mode()) {
            case "ROLLUP" -> "rollup (" + colList + ")";
            case "CUBE" -> "cube (" + colList + ")";
            default -> colList;
        };
        StringBuilder select = new StringBuilder("select ");
        for (int i = 0; i < cols.size(); i++) {
            select.append(cols.get(i)).append("::text as d").append(i).append(", grouping(").append(cols.get(i))
                    .append(") as g").append(i).append(", ");
        }
        String inner = "(select m.*, date_trunc('month', m." + dateCol + ")::date as month_key"
                + " from profit.v_order_margin m where " + where + ") x";
        String sql = select + measures() + " from " + inner + " group by " + grouping
                + " order by " + String.join(", ", cols.stream().map(c -> c + " nulls last").toList())
                + " limit " + (ROW_CAP + 1);
        var spec = jdbc.sql(sql);
        for (var p : params.entrySet()) {
            spec = spec.param(p.getKey(), p.getValue());
        }
        List<Map<String, Object>> raw = spec.query((rs, n) -> {
            Map<String, Object> row = new LinkedHashMap<>();
            Map<String, Object> keys = new LinkedHashMap<>();
            Map<String, Object> flags = new LinkedHashMap<>();
            for (int i = 0; i < cols.size(); i++) {
                keys.put(r.dims().get(i), rs.getString("d" + i));
                flags.put(r.dims().get(i), rs.getInt("g" + i) == 1);
            }
            row.put("keys", keys);
            row.put("grouping", flags);
            row.putAll(readMeasures(rs));
            return row;
        }).list();
        boolean truncated = raw.size() > ROW_CAP;
        List<Map<String, Object>> rows = new ArrayList<>(truncated ? raw.subList(0, ROW_CAP) : raw);
        resolveParties(rows, r.dims());
        var totalSpec = jdbc.sql("select " + measures() + " from " + inner);
        for (var p : params.entrySet()) {
            totalSpec = totalSpec.param(p.getKey(), p.getValue());
        }
        Map<String, Object> totals = totalSpec.query((rs, n) -> readMeasures(rs)).single();
        return new Cube(currency, r.from(), r.to(), r.dateBasis(), r.dims(), r.mode(), rows, totals, ROW_CAP,
                truncated);
    }

    private static String measures() {
        StringBuilder s = new StringBuilder();
        s.append("count(distinct order_key) filter (where order_key not like 'UNALLOCATED:%') as orders, ");
        s.append("coalesce(sum(delivered_qty) filter (where component = 'REVENUE'), 0) as units, ");
        for (var m : MEASURES.entrySet()) {
            s.append("coalesce(sum(amount_minor) filter (where component = '").append(m.getKey()).append("'), 0) as ")
                    .append(m.getValue()).append(", ");
        }
        s.append("coalesce(sum(amount_minor), 0) as contribution, ");
        s.append("coalesce(sum(abs(amount_minor)) filter (where provenance = 'ESTIMATED'), 0) as estimated, ");
        s.append("coalesce(sum(abs(amount_minor)) filter (where provenance = 'ALLOCATED'), 0) as allocated");
        return s.toString();
    }

    private static Map<String, Object> readMeasures(ResultSet rs) throws SQLException {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("orders", rs.getLong("orders"));
        m.put("units", rs.getLong("units"));
        for (String name : MEASURES.values()) {
            m.put(name, rs.getLong(name));
        }
        long contribution = rs.getLong("contribution");
        m.put("contributionMinor", contribution);
        m.put("marginBp", marginBp(contribution, rs.getLong("revenueMinor") + rs.getLong("returnsMinor")));
        m.put("estimatedMinor", rs.getLong("estimated"));
        m.put("allocatedMinor", rs.getLong("allocated"));
        return m;
    }

    /** {@code round_half_up(10000 x contribution / denominator)}, null when the denominator is not positive. */
    static Long marginBp(long contribution, long denominator) {
        if (denominator <= 0) {
            return null;
        }
        return BigDecimal.valueOf(contribution).multiply(BigDecimal.valueOf(10_000))
                .divide(BigDecimal.valueOf(denominator), 0, RoundingMode.HALF_UP).longValueExact();
    }

    /** Provider and carrier keys become {@code {id, code}}. */
    @SuppressWarnings("unchecked")
    private void resolveParties(List<Map<String, Object>> rows, List<String> dims) {
        if (!dims.contains("provider") && !dims.contains("carrier")) {
            return;
        }
        Set<UUID> ids = new HashSet<>();
        for (Map<String, Object> row : rows) {
            Map<String, Object> keys = (Map<String, Object>) row.get("keys");
            for (String d : List.of("provider", "carrier")) {
                if (keys.get(d) instanceof String s) {
                    ids.add(UUID.fromString(s));
                }
            }
        }
        Map<UUID, String> codes = partyCodes(ids);
        for (Map<String, Object> row : rows) {
            Map<String, Object> keys = (Map<String, Object>) row.get("keys");
            for (String d : List.of("provider", "carrier")) {
                if (keys.containsKey(d) && keys.get(d) instanceof String s) {
                    UUID id = UUID.fromString(s);
                    Map<String, Object> party = new LinkedHashMap<>();
                    party.put("id", id);
                    party.put("code", codes.get(id));
                    keys.put(d, party);
                }
            }
        }
    }

    private Map<UUID, String> partyCodes(Collection<UUID> ids) {
        Map<UUID, String> codes = new HashMap<>();
        if (ids.isEmpty()) {
            return codes;
        }
        jdbc.sql("select id, code from party where id in (:ids)").param("ids", ids)
                .query((ResultSet rs) -> {
                    codes.put(rs.getObject(1, UUID.class), rs.getString(2));
                });
        return codes;
    }

    // --- E4 ---------------------------------------------------------------------------------------------------------

    public record OrderDetail(String orderKey, UUID orderId, String orderNumber, String channel, String paymentMethod,
            String paymentClass, String region, String outcome, LocalDate orderDate, LocalDate outcomeDate,
            Map<String, Object> provider, Map<String, Object> carrier, String currency, List<Map<String, Object>> lines,
            Map<String, Object> totals, Map<String, Object> provenanceSummary, long contributionMinor) {
    }

    private record StoredRow(String orderKey, UUID orderId, String orderNumber, String lineKey, String sku,
            String component, String provenance, long amount, String currency, String channel, UUID provider,
            UUID carrier, String paymentMethod, String paymentClass, String region, String outcome,
            LocalDate orderDate, LocalDate outcomeDate, int qty, int deliveredQty, String sources) {
    }

    @Transactional(readOnly = true)
    public OrderDetail order(UUID entity, String orderKey) {
        List<StoredRow> rows = jdbc.sql("""
                        select order_key, order_id, order_number, line_key, sku, component, provenance, amount_minor,
                               currency, channel, provider_party_id, carrier_party_id, payment_method, payment_class,
                               region, outcome, order_date, outcome_date, qty, delivered_qty, sources::text
                        from profit.order_margin where entity_id = :e and order_key = :k
                        order by line_key, component
                        """)
                .param("e", entity).param("k", orderKey)
                .query((rs, n) -> new StoredRow(rs.getString(1), rs.getObject(2, UUID.class), rs.getString(3),
                        rs.getString(4), rs.getString(5), rs.getString(6), rs.getString(7), rs.getLong(8),
                        rs.getString(9), rs.getString(10), rs.getObject(11, UUID.class), rs.getObject(12, UUID.class),
                        rs.getString(13), rs.getString(14), rs.getString(15), rs.getString(16),
                        rs.getObject(17, LocalDate.class), rs.getObject(18, LocalDate.class), rs.getInt(19),
                        rs.getInt(20), rs.getString(21)))
                .list();
        if (rows.isEmpty()) {
            throw new DomainException("order_margin_not_found", "No margin rows for order key " + orderKey + ".",
                    org.springframework.http.HttpStatus.NOT_FOUND);
        }
        StoredRow head = rows.getFirst();
        Map<String, List<StoredRow>> byLine = new LinkedHashMap<>();
        rows.forEach(row -> byLine.computeIfAbsent(row.lineKey(), k -> new ArrayList<>()).add(row));
        List<Map<String, Object>> lines = new ArrayList<>();
        Map<String, Long> perComponent = new LinkedHashMap<>();
        MEASURES.keySet().forEach(c -> perComponent.put(c, 0L));
        long actual = 0;
        long estimated = 0;
        long allocated = 0;
        long contribution = 0;
        for (var entry : byLine.entrySet()) {
            List<Map<String, Object>> components = new ArrayList<>();
            long lineTotal = 0;
            StoredRow first = entry.getValue().getFirst();
            List<StoredRow> ordered = new ArrayList<>(entry.getValue());
            ordered.sort(java.util.Comparator.comparingInt(
                    x -> OrderMarginCalculator.COMPONENTS.indexOf(x.component())));
            for (StoredRow row : ordered) {
                Map<String, Object> c = new LinkedHashMap<>();
                c.put("component", row.component());
                c.put("provenance", row.provenance());
                c.put("amountMinor", row.amount());
                JsonNode sources = json.readTree(row.sources());
                c.put("sources", sources);
                components.add(c);
                lineTotal += row.amount();
                perComponent.merge(row.component(), row.amount(), Long::sum);
                switch (row.provenance()) {
                    case "ESTIMATED" -> estimated += Math.abs(row.amount());
                    case "ALLOCATED" -> allocated += Math.abs(row.amount());
                    default -> actual += Math.abs(row.amount());
                }
            }
            contribution += lineTotal;
            Map<String, Object> line = new LinkedHashMap<>();
            line.put("lineKey", entry.getKey());
            line.put("sku", first.sku());
            line.put("qty", first.qty());
            line.put("deliveredQty", first.deliveredQty());
            line.put("components", components);
            line.put("contributionMinor", lineTotal);
            lines.add(line);
        }
        Map<String, Object> totals = new LinkedHashMap<>();
        perComponent.forEach((c, v) -> totals.put(MEASURES.get(c), v));
        totals.put("contributionMinor", contribution);
        totals.put("marginBp", marginBp(contribution, perComponent.get("REVENUE") + perComponent.get("RETURNS")));
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("actualMinor", actual);
        summary.put("estimatedMinor", estimated);
        summary.put("allocatedMinor", allocated);
        Set<UUID> partyIds = new HashSet<>();
        if (head.provider() != null) {
            partyIds.add(head.provider());
        }
        if (head.carrier() != null) {
            partyIds.add(head.carrier());
        }
        Map<UUID, String> codes = partyCodes(partyIds);
        return new OrderDetail(head.orderKey(), head.orderId(), head.orderNumber(), head.channel(),
                head.paymentMethod(), head.paymentClass(), head.region(), head.outcome(), head.orderDate(),
                head.outcomeDate(), party(head.provider(), codes), party(head.carrier(), codes), head.currency(),
                lines, totals, summary, contribution);
    }

    private static Map<String, Object> party(UUID id, Map<UUID, String> codes) {
        if (id == null) {
            return null;
        }
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("id", id);
        p.put("code", codes.get(id));
        return p;
    }
}
