package app.mizan.disputes.internal;

import app.mizan.disputes.ClaimLineDecision;
import app.mizan.disputes.ClaimState;
import app.mizan.disputes.ExceptionState;
import app.mizan.disputes.ExceptionType;
import app.mizan.disputes.RecoveryComponent;
import app.mizan.disputes.RecoveryKind;
import app.mizan.disputes.RecoveryState;
import app.mizan.disputes.internal.Rows.AllocationRow;
import app.mizan.disputes.internal.Rows.ClaimRow;
import app.mizan.disputes.internal.Rows.ExceptionRow;
import app.mizan.disputes.internal.Rows.LineRow;
import app.mizan.disputes.internal.Rows.RecoveryRow;
import app.mizan.platform.web.DomainException;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import app.mizan.platform.time.AppClock;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads and locks the five disputes tables for the services (docs/spec/disputes.md section 3). Row level security
 * confines every query to the bound tenant and entity scope; commands lock rows in id order.
 */
@Component
class DisputesStore {

    static final String EXCEPTION_COLUMNS = """
            e.id, e.entity_id, e.type, e.state, e.evidence_key, e.provider_party_id, e.shipment_id, e.awb,
            e.statement_id, e.statement_line_ids, e.component, e.fee_type, e.currency, e.exposure_minor,
            e.exposure_vat_minor, e.claimable_minor, e.recovered_minor, e.written_off_minor,
            e.liability_rule::text as liability_rule, e.contract_id, e.contract_version, e.calendar_id,
            e.claim_window_bd, e.trigger_date, e.deadline_date, e.raised_on, e.evidence::text as evidence,
            e.dismissal_reason, e.dismissed_by, e.dismissed_on, e.expired_on, e.recovered_on, e.write_off_prior_state,
            e.write_off_requested_minor, e.write_off_reason, e.write_off_requested_by, e.write_off_requested_on,
            e.write_off_approval_id, e.written_off_on, e.version
            """;

    static final String CLAIM_COLUMNS = """
            c.id, c.entity_id, c.number, c.provider_party_id, c.state, c.currency, c.period_start, c.period_end,
            c.created_on, c.submitted_on, c.acknowledged_on, c.responded_on, c.escalated_on, c.settled_on, c.closed_on,
            c.withdrawn_on, c.response_time_bd, c.response_due_on, c.provider_reference, c.digits, c.recipient_email,
            c.evidence_pack_document_id, c.evidence_csv_document_id, c.email_document_id, c.note,
            c.withdrawal_reason, c.created_by, c.version
            """;

    static final String LINE_COLUMNS = """
            l.id, l.claim_id, l.exception_id, l.line_no, l.released, l.released_on, l.claimed_minor, l.decision,
            l.accepted_minor, l.reason_code, l.decided_on, l.decision_source, l.response_statement_id,
            l.response_line_id, l.rejection_accepted_by, l.rejection_accepted_on, l.rejection_note
            """;

    static final String RECOVERY_COLUMNS = """
            r.id, r.entity_id, r.claim_id, r.provider_party_id, r.kind, r.state, r.document_number, r.document_date,
            r.currency, r.net_minor, r.vat_minor, r.amount_minor, r.allocated_minor, r.receivable_key, r.statement_id,
            r.statement_line_id, r.attachment_document_id, r.proposed_allocations::text as proposed_allocations,
            r.approval_request_id, r.recorded_on, r.recorded_by, r.note, r.version
            """;

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final AppClock clock;

    DisputesStore(JdbcClient jdbc, JsonMapper json, AppClock clock) {
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
    }

    /** Wall-clock time for updated_at (business SQL never reads the database clock). */
    Timestamp now() {
        return Timestamp.from(clock.instant());
    }

    JdbcClient jdbc() {
        return jdbc;
    }

    // --- exceptions -----------------------------------------------------------------------------------------------------

    Optional<ExceptionRow> exception(UUID id, boolean lock) {
        return jdbc.sql("select " + EXCEPTION_COLUMNS + " from disputes.exception_item e where e.id = :id"
                        + (lock ? " for update" : ""))
                .param("id", id)
                .query(this::exceptionRow)
                .optional();
    }

    /** Locks the exceptions in id order (deadlock-free with the allocation trigger and the detectors). */
    List<ExceptionRow> lockExceptions(Collection<UUID> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("select " + EXCEPTION_COLUMNS
                        + " from disputes.exception_item e where e.id = any(:ids) order by e.id for update")
                .param("ids", ids.toArray(UUID[]::new))
                .query(this::exceptionRow)
                .list();
    }

    ExceptionRow requireException(UUID id, UUID entityId, boolean lock) {
        return exception(id, lock).filter(e -> entityId == null || e.entityId().equals(entityId))
                .orElseThrow(() -> DomainException.notFound("Exception", id));
    }

    void bumpException(UUID id, ExceptionState state) {
        jdbc.sql("""
                        update disputes.exception_item set state = :state, version = version + 1, updated_at = :now
                        where id = :id
                        """)
                .param("now", now()).param("state", state.name()).param("id", id).update();
    }

    // --- claims ---------------------------------------------------------------------------------------------------------

    Optional<ClaimRow> claim(UUID id, boolean lock) {
        return jdbc.sql("select " + CLAIM_COLUMNS + " from disputes.claim c where c.id = :id" + (lock ? " for update" : ""))
                .param("id", id)
                .query(this::claimRow)
                .optional();
    }

    ClaimRow requireClaim(UUID id, UUID entityId, boolean lock) {
        return claim(id, lock).filter(c -> entityId == null || c.entityId().equals(entityId))
                .orElseThrow(() -> DomainException.notFound("Claim", id));
    }

    void touchClaim(UUID id) {
        jdbc.sql("update disputes.claim set version = version + 1, updated_at = :now where id = :id")
                .param("now", now()).param("id", id).update();
    }

    /** Every line of a claim, in line order. */
    List<LineRow> lines(UUID claimId) {
        return jdbc.sql("select " + LINE_COLUMNS + " from disputes.claim_line l where l.claim_id = :claimId order by l.line_no")
                .param("claimId", claimId)
                .query(this::lineRow)
                .list();
    }

    List<LineRow> heldLines(UUID claimId) {
        return lines(claimId).stream().filter(LineRow::held).toList();
    }

    /** The line that holds an exception now, if any. */
    Optional<LineRow> heldLineOf(UUID exceptionId) {
        return jdbc.sql("select " + LINE_COLUMNS
                        + " from disputes.claim_line l where l.exception_id = :id and l.released is null")
                .param("id", exceptionId)
                .query(this::lineRow)
                .optional();
    }

    /** The claim that holds the exception now, else the one that held it last. */
    Optional<UUID> lastClaimOf(UUID exceptionId) {
        return jdbc.sql("""
                        select l.claim_id from disputes.claim_line l where l.exception_id = :id
                        order by (l.released is null) desc, l.created_at desc limit 1
                        """)
                .param("id", exceptionId)
                .query(UUID.class)
                .optional();
    }

    // --- recoveries -----------------------------------------------------------------------------------------------------

    List<RecoveryRow> recoveries(UUID claimId) {
        return jdbc.sql("select " + RECOVERY_COLUMNS + " from disputes.recovery r where r.claim_id = :claimId "
                        + "order by r.recorded_on, r.id")
                .param("claimId", claimId)
                .query(this::recoveryRow)
                .list();
    }

    Optional<RecoveryRow> recovery(UUID id, boolean lock) {
        return jdbc.sql("select " + RECOVERY_COLUMNS + " from disputes.recovery r where r.id = :id"
                        + (lock ? " for update" : ""))
                .param("id", id)
                .query(this::recoveryRow)
                .optional();
    }

    List<AllocationRow> allocations(UUID claimId) {
        return jdbc.sql("""
                        select a.id, a.recovery_id, a.claim_id, a.exception_id, a.amount_minor, a.vat_minor,
                               a.allocated_on
                        from disputes.recovery_allocation a where a.claim_id = :claimId order by a.exception_id
                        """)
                .param("claimId", claimId)
                .query((rs, n) -> new AllocationRow(rs.getObject("id", UUID.class),
                        rs.getObject("recovery_id", UUID.class), rs.getObject("claim_id", UUID.class),
                        rs.getObject("exception_id", UUID.class), rs.getLong("amount_minor"), rs.getLong("vat_minor"),
                        rs.getObject("allocated_on", LocalDate.class)))
                .list();
    }

    // --- contract terms and platform lookups ---------------------------------------------------------------------

    /** The contract version a disputes rule reads (settlement.v_contract_terms). */
    record Terms(UUID contractId, Integer version, UUID calendarId, JsonNode liability, JsonNode claimWindows,
            Integer responseTimeBd, JsonNode terms) {

        int windowFor(app.mizan.disputes.ExceptionType type) {
            JsonNode window = claimWindows == null ? null : claimWindows.get(type.name());
            return window != null && window.canConvertToInt() && window.asInt() > 0 ? window.asInt()
                    : ExceptionsService.DEFAULT_WINDOW_BD;
        }
    }

    /**
     * The contract of the provider in force on {@code date}, else the one in force on {@code fallbackDate} (an exception
     * whose trigger date precedes the first contract still gets its windows and rules), else none.
     */
    Optional<Terms> terms(UUID entityId, UUID providerId, LocalDate date, LocalDate fallbackDate) {
        Optional<Terms> found = termsOn(entityId, providerId, date);
        return found.isPresent() || fallbackDate == null ? found : termsOn(entityId, providerId, fallbackDate);
    }

    private Optional<Terms> termsOn(UUID entityId, UUID providerId, LocalDate date) {
        return jdbc.sql("""
                        select t.contract_id, t.version, t.calendar_id, t.liability_rule::text as liability,
                               t.claim_windows::text as windows, t.response_time_bd, t.terms::text as terms
                        from settlement.v_contract_terms t
                        where t.entity_id = :entityId and t.provider_party_id = :providerId
                          and t.effective_from <= :date and (t.effective_to is null or t.effective_to >= :date)
                        order by t.effective_from desc, t.version desc
                        limit 1
                        """)
                .param("entityId", entityId).param("providerId", providerId).param("date", date)
                .query((rs, n) -> new Terms(rs.getObject("contract_id", UUID.class),
                        (Integer) rs.getObject("version"), rs.getObject("calendar_id", UUID.class),
                        nullableTree(rs.getString("liability")), nullableTree(rs.getString("windows")),
                        (Integer) rs.getObject("response_time_bd"), nullableTree(rs.getString("terms"))))
                .optional();
    }

    /** The calendar of a legal entity. */
    UUID entityCalendar(UUID entityId) {
        return jdbc.sql("select platform_entity_calendar(:entityId)").param("entityId", entityId)
                .query(UUID.class).single();
    }

    /**
     * The debit balance still open on the Cash-at-courier item {@code SHIPMENT:{awb}} of the entity
     * ({@code ledger.v_open_item}), 0 when the item is closed, credit-side or absent. A COD write-off never credits more
     * than this (fix M2): the write-off line has no other place for the excess.
     */
    long openCodBalance(UUID entityId, String awb) {
        if (awb == null) {
            return 0;
        }
        return jdbc.sql("""
                        select coalesce(sum(greatest(oi.balance_minor, 0)), 0)
                        from ledger.v_open_item oi
                        where oi.entity_id = :entityId and oi.account_system_key = 'CASH_AT_COURIER'
                          and oi.item_key = 'SHIPMENT:' || cast(:awb as text) and oi.closed_on is null
                        """)
                .param("entityId", entityId).param("awb", awb).query(Long.class).single();
    }

    /** True when the entity has an approval policy for the subject type in force on {@code date}. */
    boolean hasActivePolicy(UUID entityId, String subjectType, LocalDate date) {
        return jdbc.sql("""
                        select exists (select 1 from approval_policy p
                                       where p.entity_id = :entityId and p.subject_type = :subjectType
                                         and p.state in ('ACTIVE', 'SUPERSEDED') and p.effective_from <= :date
                                         and (p.effective_to is null or p.effective_to >= :date))
                        """)
                .param("entityId", entityId).param("subjectType", subjectType).param("date", date)
                .query(Boolean.class).single();
    }

    JsonNode nullableTree(String text) {
        return text == null ? null : json.readTree(text);
    }

    // --- row mappers ----------------------------------------------------------------------------------------------------

    ExceptionRow exceptionRow(ResultSet rs, int n) throws SQLException {
        String prior = rs.getString("write_off_prior_state");
        return new ExceptionRow(rs.getObject("id", UUID.class), rs.getObject("entity_id", UUID.class),
                ExceptionType.valueOf(rs.getString("type")), ExceptionState.valueOf(rs.getString("state")),
                rs.getString("evidence_key"), rs.getObject("provider_party_id", UUID.class),
                rs.getObject("shipment_id", UUID.class), rs.getString("awb"), rs.getObject("statement_id", UUID.class),
                uuids(rs.getArray("statement_line_ids")), RecoveryComponent.valueOf(rs.getString("component")),
                rs.getString("fee_type"), rs.getString("currency"), rs.getLong("exposure_minor"),
                rs.getLong("exposure_vat_minor"), rs.getLong("claimable_minor"), rs.getLong("recovered_minor"),
                rs.getLong("written_off_minor"), tree(rs.getString("liability_rule")),
                rs.getObject("contract_id", UUID.class), (Integer) rs.getObject("contract_version"),
                rs.getObject("calendar_id", UUID.class), rs.getInt("claim_window_bd"),
                rs.getObject("trigger_date", LocalDate.class), rs.getObject("deadline_date", LocalDate.class),
                rs.getObject("raised_on", LocalDate.class), tree(rs.getString("evidence")),
                rs.getString("dismissal_reason"), rs.getObject("dismissed_by", UUID.class),
                rs.getObject("dismissed_on", LocalDate.class), rs.getObject("expired_on", LocalDate.class),
                rs.getObject("recovered_on", LocalDate.class), prior == null ? null : ExceptionState.valueOf(prior),
                (Long) rs.getObject("write_off_requested_minor"), rs.getString("write_off_reason"),
                rs.getObject("write_off_requested_by", UUID.class),
                rs.getObject("write_off_requested_on", LocalDate.class),
                rs.getObject("write_off_approval_id", UUID.class), rs.getObject("written_off_on", LocalDate.class),
                rs.getInt("version"));
    }

    ClaimRow claimRow(ResultSet rs, int n) throws SQLException {
        return new ClaimRow(rs.getObject("id", UUID.class), rs.getObject("entity_id", UUID.class),
                rs.getString("number"), rs.getObject("provider_party_id", UUID.class),
                ClaimState.valueOf(rs.getString("state")), rs.getString("currency"),
                rs.getObject("period_start", LocalDate.class), rs.getObject("period_end", LocalDate.class),
                rs.getObject("created_on", LocalDate.class), rs.getObject("submitted_on", LocalDate.class),
                rs.getObject("acknowledged_on", LocalDate.class), rs.getObject("responded_on", LocalDate.class),
                rs.getObject("escalated_on", LocalDate.class), rs.getObject("settled_on", LocalDate.class),
                rs.getObject("closed_on", LocalDate.class), rs.getObject("withdrawn_on", LocalDate.class),
                (Integer) rs.getObject("response_time_bd"), rs.getObject("response_due_on", LocalDate.class),
                rs.getString("provider_reference"), rs.getString("digits"), rs.getString("recipient_email"),
                rs.getObject("evidence_pack_document_id", UUID.class),
                rs.getObject("evidence_csv_document_id", UUID.class), rs.getObject("email_document_id", UUID.class),
                rs.getString("note"), rs.getString("withdrawal_reason"), rs.getObject("created_by", UUID.class),
                rs.getInt("version"));
    }

    LineRow lineRow(ResultSet rs, int n) throws SQLException {
        String decision = rs.getString("decision");
        return new LineRow(rs.getObject("id", UUID.class), rs.getObject("claim_id", UUID.class),
                rs.getObject("exception_id", UUID.class), rs.getInt("line_no"), rs.getString("released"),
                rs.getObject("released_on", LocalDate.class), rs.getLong("claimed_minor"),
                decision == null ? null : ClaimLineDecision.valueOf(decision), rs.getLong("accepted_minor"),
                rs.getString("reason_code"), rs.getObject("decided_on", LocalDate.class),
                rs.getString("decision_source"), rs.getObject("response_statement_id", UUID.class),
                rs.getObject("response_line_id", UUID.class), rs.getObject("rejection_accepted_by", UUID.class),
                rs.getObject("rejection_accepted_on", LocalDate.class), rs.getString("rejection_note"));
    }

    RecoveryRow recoveryRow(ResultSet rs, int n) throws SQLException {
        String proposed = rs.getString("proposed_allocations");
        return new RecoveryRow(rs.getObject("id", UUID.class), rs.getObject("entity_id", UUID.class),
                rs.getObject("claim_id", UUID.class), rs.getObject("provider_party_id", UUID.class),
                RecoveryKind.valueOf(rs.getString("kind")), RecoveryState.valueOf(rs.getString("state")),
                rs.getString("document_number"), rs.getObject("document_date", LocalDate.class),
                rs.getString("currency"), rs.getLong("net_minor"), rs.getLong("vat_minor"), rs.getLong("amount_minor"),
                rs.getLong("allocated_minor"), rs.getString("receivable_key"), rs.getObject("statement_id", UUID.class),
                rs.getObject("statement_line_id", UUID.class), rs.getObject("attachment_document_id", UUID.class),
                proposed == null ? null : tree(proposed), rs.getObject("approval_request_id", UUID.class),
                rs.getObject("recorded_on", LocalDate.class), rs.getObject("recorded_by", UUID.class),
                rs.getString("note"), rs.getInt("version"));
    }

    JsonNode tree(String text) {
        return text == null ? json.createObjectNode() : json.readTree(text);
    }

    static List<UUID> uuids(Array array) throws SQLException {
        if (array == null) {
            return List.of();
        }
        Object raw = array.getArray();
        if (raw instanceof UUID[] ids) {
            return List.of(ids);
        }
        return Arrays.stream((Object[]) raw).map(o -> o instanceof UUID u ? u : UUID.fromString(o.toString()))
                .toList();
    }
}
