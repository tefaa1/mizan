package app.mizan.ai.web;

import app.mizan.ai.AiUsage;
import app.mizan.ai.ConditionalOnAiEnabled;
import app.mizan.ai.fixtures.FixtureStore;
import app.mizan.ai.metering.AiBadges;
import app.mizan.ai.web.AiDtos.AiCallDto;
import app.mizan.ai.web.AiDtos.AiCallsResponse;
import app.mizan.ai.web.AiDtos.AiPerson;
import app.mizan.ai.web.AiDtos.AiSubject;
import app.mizan.ai.web.AiDtos.AiTraceDto;
import app.mizan.ai.web.AiDtos.AiTraceEventDto;
import app.mizan.ai.web.AiDtos.AiUsageRow;
import app.mizan.ai.web.AiDtos.AiUsageSummary;
import app.mizan.platform.time.AppClock;
import app.mizan.platform.web.DomainException;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/** Reads for {@code GET /api/ai/calls}. */
@Component
@ConditionalOnAiEnabled
class AiCallQueries {

    private static final int PAGE = 50;
    private static final String CALL = """
            select c.*, u.display_name as requested_by_name
            from ai.v_ai_call c join app_user u on u.id = c.requested_by
            """;

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final FixtureStore fixtures;
    private final AppClock clock;

    AiCallQueries(JdbcClient jdbc, JsonMapper json, FixtureStore fixtures, AppClock clock) {
        this.jdbc = jdbc;
        this.json = json;
        this.fixtures = fixtures;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public AiCallsResponse month(String monthParam, String useCase, String mode, String cursor) {
        YearMonth month = month(monthParam);
        Timestamp from = Timestamp.from(month.atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant());
        Timestamp to = Timestamp.from(month.plusMonths(1).atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant());
        Instant beforeAt = null;
        UUID beforeId = null;
        if (cursor != null) {
            try {
                String[] parts = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8).split("\\|");
                beforeAt = Instant.parse(parts[0]);
                beforeId = UUID.fromString(parts[1]);
            } catch (IllegalArgumentException | DateTimeException | ArrayIndexOutOfBoundsException e) {
                throw DomainException.badRequest("invalid_cursor",
                        "The cursor is not one this list issued. Start again without a cursor.");
            }
        }
        List<AiCallDto> calls = jdbc.sql(CALL + """
                        where c.created_at >= :from and c.created_at < :to
                          and (cast(:useCase as text) is null or c.use_case = :useCase)
                          and (cast(:mode as text) is null or c.mode = :mode)
                          and (cast(:beforeAt as timestamptz) is null
                               or (c.created_at, c.id) < (cast(:beforeAt as timestamptz), cast(:beforeId as uuid)))
                        order by c.created_at desc, c.id desc limit :limit
                        """)
                .param("from", from).param("to", to).param("useCase", useCase).param("mode", mode)
                .param("beforeAt", beforeAt == null ? null : beforeAt.toString()).param("beforeId", beforeId)
                .param("limit", PAGE + 1).query(this::call).list();
        String next = null;
        if (calls.size() > PAGE) {
            calls = calls.subList(0, PAGE);
            AiCallDto last = calls.getLast();
            next = Base64.getUrlEncoder().withoutPadding()
                    .encodeToString((last.createdAt() + "|" + last.id()).getBytes(StandardCharsets.UTF_8));
        }
        return new AiCallsResponse(summary(month), calls, next, null);
    }

    @Transactional(readOnly = true)
    public AiCallsResponse trace(UUID correlationId) {
        List<AiCallDto> calls = jdbc.sql(CALL + " where c.correlation_id = :id order by c.created_at, c.turn, c.id")
                .param("id", correlationId).query(this::call).list();
        List<AiTraceEventDto> events = jdbc.sql("""
                        select e.seq, e.at, e.kind, e.actor, e.payload::text as payload
                        from ai.ai_trace_event e where e.correlation_id = :id order by e.seq
                        """)
                .param("id", correlationId)
                .query((rs, row) -> new AiTraceEventDto(rs.getInt("seq"), rs.getTimestamp("at").toInstant(),
                        rs.getString("kind"), rs.getString("actor"), json.readTree(rs.getString("payload")))).list();
        if (calls.isEmpty() && events.isEmpty()) {
            throw new DomainException("trace_not_found", "There is no AI run with this id.", HttpStatus.NOT_FOUND);
        }
        AiCallDto first = calls.isEmpty() ? null : calls.getFirst();
        return new AiCallsResponse(null, calls, null, new AiTraceDto(correlationId,
                first == null ? null : first.useCase(),
                first == null ? null : new AiSubject(first.subjectType(), first.subjectId()),
                first == null ? null : first.requestedBy(), events));
    }

    private AiUsageSummary summary(YearMonth month) {
        long[] unpriced = new long[1];
        List<AiUsageRow> rows = jdbc.sql("""
                        select use_case, mode, sum(calls) as calls, sum(accepted) as accepted,
                               sum(unpriced_calls) as unpriced,
                               case when sum(unpriced_calls) = 0 then sum(cost_usd_micros)::bigint end as cost
                        from ai.v_ai_usage_month where month = :month group by use_case, mode order by use_case, mode
                        """)
                .param("month", month.atDay(1))
                .query((rs, row) -> {
                    unpriced[0] += rs.getLong("unpriced");
                    return new AiUsageRow(rs.getString("use_case"), rs.getString("mode"), rs.getLong("calls"),
                            rs.getLong("accepted"), longOrNull(rs, "cost"));
                }).list();
        long acceptedLayouts = jdbc.sql("""
                        select count(*) from ai.v_ai_call
                        where mode = 'LIVE' and use_case = 'template-draft' and accepted > 0
                          and created_at >= :from and created_at < :to
                        """)
                .param("from", Timestamp.from(month.atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant()))
                .param("to", Timestamp.from(month.plusMonths(1).atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant()))
                .query(Long.class).single();
        long billed = 0;
        long replays = 0;
        Long perLayout = null;
        Long perSuggestion = null;
        for (AiUsageRow row : rows) {
            if (!"LIVE".equals(row.mode())) {
                replays += row.calls();
                continue;
            }
            Long cost = row.costUsdMicros();
            if (cost == null) {
                continue;
            }
            billed += cost;
            if ("template-draft".equals(row.useCase()) && acceptedLayouts > 0) {
                perLayout = cost / acceptedLayouts;
            } else if ("match-suggest".equals(row.useCase()) && row.accepted() > 0) {
                perSuggestion = cost / row.accepted();
            }
        }
        return new AiUsageSummary(month.toString(), rows, unpriced[0] == 0 ? billed : null, unpriced[0], replays,
                perLayout, perSuggestion);
    }

    private YearMonth month(String value) {
        if (value == null || value.isBlank()) {
            return YearMonth.from(clock.instant().atZone(ZoneOffset.UTC));
        }
        try {
            return YearMonth.parse(value);
        } catch (DateTimeException e) {
            throw DomainException.badRequest("invalid_month", "month has the form yyyy-MM.");
        }
    }

    private AiCallDto call(ResultSet rs, int row) throws SQLException {
        String model = rs.getString("answered_model") == null ? rs.getString("requested_model")
                : rs.getString("answered_model");
        LocalDate recordedOn = "recorded".equals(rs.getString("provenance"))
                ? fixtures.recordedOn(rs.getString("use_case"), rs.getString("scenario_key"),
                        rs.getString("prompt_version")).map(LocalDate::parse).orElse(null) : null;
        return new AiCallDto(rs.getObject("id", UUID.class), rs.getObject("correlation_id", UUID.class),
                rs.getString("use_case"), rs.getInt("turn"), rs.getString("mode"), rs.getString("provenance"),
                AiBadges.of(rs.getString("provenance"), rs.getString("outcome"), model, rs.getString("effort"),
                        recordedOn),
                rs.getString("prompt_version"), rs.getString("fixture_set_version"), rs.getString("subject_type"),
                rs.getObject("subject_id", UUID.class),
                new AiPerson(rs.getObject("requested_by", UUID.class), rs.getString("requested_by_name")),
                rs.getString("requested_model"), rs.getString("answered_model"), rs.getBoolean("fallback"),
                rs.getString("effort"), new AiUsage(longOrNull(rs, "input_tokens"), longOrNull(rs, "output_tokens"),
                longOrNull(rs, "thinking_tokens"), longOrNull(rs, "cache_read_tokens"),
                longOrNull(rs, "cache_write_tokens")), rs.getLong("latency_ms"), rs.getString("stop_reason"),
                rs.getString("refusal_category"), rs.getString("outcome"), rs.getString("detail"),
                rs.getInt("proposals"), rs.getInt("accepted"), longOrNull(rs, "cost_usd_micros"),
                rs.getBoolean("billed"), rs.getTimestamp("created_at").toInstant());
    }

    private static Long longOrNull(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }
}
