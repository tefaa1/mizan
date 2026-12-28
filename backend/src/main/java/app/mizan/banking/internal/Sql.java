package app.mizan.banking.internal;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.StringJoiner;
import java.util.UUID;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Small SQL helpers of the banking module. */
final class Sql {

    private Sql() {
    }

    /** A Postgres array literal of uuids, bound as text and cast with {@code cast(:x as uuid[])}. */
    static String uuidArray(Collection<UUID> ids) {
        StringJoiner joiner = new StringJoiner(",", "{", "}");
        for (UUID id : ids) {
            joiner.add(id.toString());
        }
        return joiner.toString();
    }

    /** A Postgres array literal of texts (quoted), bound as text and cast with {@code cast(:x as text[])}. */
    static String textArray(Collection<String> values) {
        StringJoiner joiner = new StringJoiner(",", "{", "}");
        for (String value : values) {
            joiner.add("\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"");
        }
        return joiner.toString();
    }

    /** Takes a transaction-scoped advisory lock. */
    static void advisoryLock(JdbcClient jdbc, String key) {
        jdbc.sql("select pg_advisory_xact_lock(hashtextextended(:key, 0))")
                .param("key", key)
                .query((RowCallbackHandler) row -> {
                });
    }

    /** The auto-match lock of one money account: runs of one account serialize. */
    static void autoMatchLock(JdbcClient jdbc, UUID moneyAccountId) {
        advisoryLock(jdbc, "banking:auto-match:" + moneyAccountId);
    }

    /** The allocation lock of an entity and currency (docs/spec/banking.md 14). */
    static void allocationLock(JdbcClient jdbc, UUID entityId, String currency) {
        advisoryLock(jdbc, "banking:allocation:" + entityId + ":" + currency);
    }

    static Timestamp ts(Instant instant) {
        return instant == null ? null : Timestamp.from(instant);
    }

    static Instant instant(java.sql.ResultSet rs, String column) throws java.sql.SQLException {
        Timestamp ts = rs.getTimestamp(column);
        return ts == null ? null : ts.toInstant();
    }

    static java.time.LocalDate date(java.sql.ResultSet rs, String column) throws java.sql.SQLException {
        java.sql.Date date = rs.getDate(column);
        return date == null ? null : date.toLocalDate();
    }

    static Long nullableLong(java.sql.ResultSet rs, String column) throws java.sql.SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }

    static Integer nullableInt(java.sql.ResultSet rs, String column) throws java.sql.SQLException {
        int value = rs.getInt(column);
        return rs.wasNull() ? null : value;
    }
}
