package app.mizan.reporting.internal;

import app.mizan.platform.web.DomainException;
import app.mizan.reporting.web.ProviderReport;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The provider reports of R2a (r2a 3, RP1): scorecard, leakage and courier balance tie-out. */
@Service
public class ProviderReports {

    public static final List<String> VIEWS = List.of("SCORECARD", "LEAKAGE", "BALANCE_TIEOUT");

    private final JdbcClient jdbc;

    ProviderReports(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(readOnly = true)
    public ProviderReport report(UUID entityId, String view, UUID provider, String from, String to, UUID statementId) {
        if (view == null || !VIEWS.contains(view)) {
            throw new DomainException("view_required", "view must be one of " + VIEWS + ".",
                    HttpStatus.UNPROCESSABLE_ENTITY, Map.of("allowed", VIEWS));
        }
        return switch (view) {
            case "SCORECARD" -> scorecard(entityId, provider, from, to);
            case "LEAKAGE" -> leakage(entityId, provider, from, to);
            default -> tieout(entityId, provider, statementId);
        };
    }

    private ProviderReport scorecard(UUID entityId, UUID provider, String from, String to) {
        List<Map<String, Object>> rows = new ArrayList<>();
        jdbc.sql("""
                        select s.provider_party_id, s.provider_code, s.period, s.parcels_shipped, s.parcels_delivered,
                               s.parcels_returned, s.rto_k, s.rto_n, s.fees_minor, s.fee_per_parcel_minor,
                               s.lines_audited, s.lines_overcharged, s.lag_p50_bd, s.lag_p90_bd, s.lag_sample_size,
                               s.claimable_minor, s.recovered_minor, s.currency
                        from reporting.v_courier_scorecard s
                        where s.entity_id = :entity
                          and (cast(:provider as uuid) is null or s.provider_party_id = cast(:provider as uuid))
                          and (cast(:from as text) is null or s.period >= cast(:from as text))
                          and (cast(:to as text) is null or s.period <= cast(:to as text))
                        order by s.provider_code, s.period
                        """)
                .param("entity", entityId)
                .param("provider", provider)
                .param("from", from)
                .param("to", to)
                .query((rs, n) -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("providerPartyId", rs.getObject("provider_party_id", UUID.class));
                    row.put("providerCode", rs.getString("provider_code"));
                    row.put("period", rs.getString("period"));
                    row.put("parcelsShipped", rs.getLong("parcels_shipped"));
                    row.put("parcelsDelivered", rs.getLong("parcels_delivered"));
                    row.put("parcelsReturned", rs.getLong("parcels_returned"));
                    row.put("rto", ratio(rs.getLong("rto_k"), rs.getLong("rto_n")));
                    row.put("feesMinor", rs.getLong("fees_minor"));
                    row.put("feePerParcelMinor", rs.getLong("fee_per_parcel_minor"));
                    row.put("overcharged", ratio(rs.getLong("lines_overcharged"), rs.getLong("lines_audited")));
                    row.put("p50LagBusinessDays", rs.getObject("lag_p50_bd"));
                    row.put("p90LagBusinessDays", rs.getObject("lag_p90_bd"));
                    row.put("lagSampleSize", rs.getLong("lag_sample_size"));
                    row.put("claimableMinor", rs.getLong("claimable_minor"));
                    row.put("recoveredMinor", rs.getLong("recovered_minor"));
                    row.put("currency", rs.getString("currency"));
                    return row;
                })
                .list()
                .forEach(rows::add);
        return new ProviderReport("SCORECARD", rows, null, null);
    }

    static Map<String, Object> ratio(long k, long n) {
        Map<String, Object> ratio = new LinkedHashMap<>();
        ratio.put("k", k);
        ratio.put("n", n);
        return ratio;
    }

    static final List<String> LEAKAGE_AMOUNTS = List.of("exposureMinor", "claimableMinor", "claimedMinor",
            "expiredMinor", "recoveredMinor", "writtenOffMinor");

    private ProviderReport leakage(UUID entityId, UUID provider, String from, String to) {
        List<Map<String, Object>> rows = jdbc.sql("""
                        select l.provider_party_id, l.provider_code, l.period, l.exception_count, l.exposure_minor,
                               l.claimable_minor, l.claimed_minor, l.expired_minor, l.recovered_minor,
                               l.written_off_minor, l.currency
                        from reporting.v_leakage l
                        where l.entity_id = :entity
                          and (cast(:provider as uuid) is null or l.provider_party_id = cast(:provider as uuid))
                          and (cast(:from as text) is null or l.period >= cast(:from as text))
                          and (cast(:to as text) is null or l.period <= cast(:to as text))
                        order by l.provider_code, l.period
                        """)
                .param("entity", entityId)
                .param("provider", provider)
                .param("from", from)
                .param("to", to)
                .query((rs, n) -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("providerPartyId", rs.getObject("provider_party_id", UUID.class));
                    row.put("providerCode", rs.getString("provider_code"));
                    row.put("period", rs.getString("period"));
                    row.put("exceptionCount", rs.getLong("exception_count"));
                    row.put("exposureMinor", rs.getLong("exposure_minor"));
                    row.put("claimableMinor", rs.getLong("claimable_minor"));
                    row.put("claimedMinor", rs.getLong("claimed_minor"));
                    row.put("expiredMinor", rs.getLong("expired_minor"));
                    row.put("recoveredMinor", rs.getLong("recovered_minor"));
                    row.put("writtenOffMinor", rs.getLong("written_off_minor"));
                    row.put("currency", rs.getString("currency"));
                    return row;
                })
                .list();
        Map<String, Object> totals = new LinkedHashMap<>();
        totals.put("exceptionCount", rows.stream().mapToLong(r -> (Long) r.get("exceptionCount")).sum());
        for (String key : LEAKAGE_AMOUNTS) {
            totals.put(key, rows.stream().mapToLong(r -> (Long) r.get(key)).sum());
        }
        return new ProviderReport("LEAKAGE", rows, totals, null);
    }

    private ProviderReport tieout(UUID entityId, UUID provider, UUID statementId) {
        // default: the latest BALANCE_REPORT per provider
        List<Map<String, Object>> rows = jdbc.sql("""
                        select t.statement_id, t.provider_party_id, t.provider_code, t.as_of_date, t.reported_minor,
                               t.book_minor, t.difference_minor, t.tolerance_minor, t.flagged, t.awb_differences,
                               s.currency
                        from reporting.v_courier_balance_tieout t
                        join intake.v_statement s on s.id = t.statement_id
                        where t.entity_id = :entity
                          and (cast(:provider as uuid) is null or t.provider_party_id = cast(:provider as uuid))
                          and (case when cast(:statement as uuid) is not null then t.statement_id = cast(:statement as uuid)
                                    else not exists (select 1 from intake.v_statement s2
                                                     where s2.entity_id = s.entity_id and s2.kind = 'BALANCE_REPORT'
                                                       and s2.counterparty_party_id = s.counterparty_party_id
                                                       and (s2.period_end, s2.revision, s2.id)
                                                           > (s.period_end, s.revision, s.id)) end)
                        order by t.provider_code, t.as_of_date desc
                        """)
                .param("entity", entityId)
                .param("provider", provider)
                .param("statement", statementId)
                .query((rs, n) -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("statementId", rs.getObject("statement_id", UUID.class));
                    row.put("providerPartyId", rs.getObject("provider_party_id", UUID.class));
                    row.put("providerCode", rs.getString("provider_code"));
                    row.put("asOfDate", rs.getObject("as_of_date", java.time.LocalDate.class));
                    row.put("reportedMinor", rs.getLong("reported_minor"));
                    row.put("bookMinor", rs.getLong("book_minor"));
                    row.put("differenceMinor", rs.getLong("difference_minor"));
                    row.put("toleranceMinor", rs.getLong("tolerance_minor"));
                    row.put("flagged", rs.getBoolean("flagged"));
                    row.put("awbDifferences", rs.getLong("awb_differences"));
                    row.put("currency", rs.getString("currency"));
                    return row;
                })
                .list();
        List<Map<String, Object>> lines = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            UUID statement = (UUID) row.get("statementId");
            List<Map<String, Object>> differences = new ArrayList<>();
            row.put("differences", differences);
            jdbc.sql("""
                            select l.awb, l.shipment_id, l.order_number, l.reported_minor, l.book_minor,
                                   l.difference_minor, l.reason
                            from reporting.fn_courier_balance_tieout_lines(:statement) l
                            """)
                    .param("statement", statement)
                    .query((rs, n) -> {
                        Map<String, Object> line = new LinkedHashMap<>();
                        line.put("statementId", statement);
                        line.put("providerCode", row.get("providerCode"));
                        line.put("awb", rs.getString("awb"));
                        line.put("shipmentId", rs.getObject("shipment_id", UUID.class));
                        line.put("orderNumber", rs.getString("order_number"));
                        line.put("reportedMinor", rs.getLong("reported_minor"));
                        line.put("bookMinor", rs.getLong("book_minor"));
                        line.put("differenceMinor", rs.getLong("difference_minor"));
                        line.put("reason", rs.getString("reason"));
                        line.put("kind", rs.getString("reason"));
                        return line;
                    })
                    .list()
                    .forEach(line -> {
                        lines.add(line);
                        differences.add(line);
                    });
        }
        return new ProviderReport("BALANCE_TIEOUT", rows, null, lines);
    }
}
