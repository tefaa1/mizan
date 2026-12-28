package app.mizan.platform.web;

import java.lang.reflect.Method;
import java.net.URI;
import java.sql.SQLException;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Maps the database's business invariants to problem responses (SPEC 2.5): the custom SQLSTATEs {@code MZ001} ..
 * {@code MZ009} (R1), {@code MZ010} .. {@code MZ032} (R2) raised by triggers and functions, and the named constraints that back some of them. The database's own
 * message is never echoed; the problem carries a fixed detail sentence and, for SQLSTATEs, the members listed per
 * mapping, read from the JSON in the error's {@code detail} (triggers raise
 * {@code using errcode = 'MZ004', detail = json_build_object('rule', ...)::text}). Members not listed are dropped.
 *
 * <p>{@link ProblemDetailsAdvice} applies it to every exception before falling back to its generic handling.
 */
public final class SqlStateProblems {

    /**
     * How one database error becomes a problem.
     *
     * @param members      members copied from the error's detail JSON (when present)
     * @param fixedMembers members always added (for constraints, whose detail is not JSON)
     */
    public record Mapping(HttpStatus status, URI type, String code, String detail, List<String> members,
            Map<String, Object> fixedMembers) {

        public Mapping {
            members = List.copyOf(members);
            fixedMembers = Map.copyOf(fixedMembers);
        }

        Mapping withFixed(String name, Object value) {
            return new Mapping(status, type, code, detail, List.of(), Map.of(name, value));
        }
    }

    private static final Mapping PERIOD_CLOSED = conflict("period-closed", "period_closed",
            "The accounting period is closed for this date.", "periodId");
    private static final Mapping UNBALANCED_JOURNAL = conflict("unbalanced-journal", "unbalanced_journal",
            "The journal does not balance.", "journalId");
    private static final Mapping OPEN_ITEM_CROSSES_ZERO = conflict("open-item-would-cross-zero",
            "open_item_would_cross_zero", "The posting would move the open item past zero.", "openItemKey");
    private static final Mapping SEGREGATION_OF_DUTIES = conflict("segregation-of-duties", "segregation_of_duties",
            "The same person cannot perform both steps of this control.", "rule");
    private static final Mapping JOURNAL_GENERATION = conflict("journal-generation", "journal_generation",
            "This business event already has a journal of that generation.", "businessEventId");
    private static final Mapping ALREADY_REVERSED = conflict("already-reversed", "already_reversed",
            "The journal has already been reversed.", "journalId");
    private static final Mapping OVER_RECOVERY = conflict("over-recovery", "over_recovery",
            "The recovery exceeds the claimable amount.", "exceptionId");
    private static final Mapping IMMUTABLE = conflict("immutable", "immutable",
            "This record can no longer be changed.", "rule");
    private static final Mapping ALLOCATION_EXCEEDS_OPEN_AMOUNT = conflict("allocation-exceeds-open-amount",
            "allocation_exceeds_open_amount", "The allocation exceeds the open amount.", "billId");

    // R2a (docs/spec/r2a.md 2.10)
    private static final Mapping INVALID_TRANSITION = conflict("invalid-transition", "invalid_transition",
            "The record cannot move to that state.", "subjectType", "from", "to");
    private static final Mapping DOCUMENT_TOTALS_MISMATCH = conflict("document-totals-mismatch",
            "document_totals_mismatch", "The document header does not equal the sum of its lines.", "documentId");
    private static final Mapping BANK_ACCOUNT_NOT_ACTIVE = conflict("bank-account-not-active",
            "bank_account_not_active", "The payee bank account is not active.", "partyId");
    private static final Mapping DUPLICATE_BILL = conflict("duplicate-bill", "duplicate_bill",
            "A bill with this vendor invoice number already exists.");
    private static final Mapping BANK_CHANGE_PENDING = conflict("bank-change-pending", "bank_change_pending",
            "A bank account change is already pending for this party.");
    private static final Mapping OPEN_ADVANCE_EXISTS = conflict("open-advance-exists", "open_advance_exists",
            "An open advance with this purpose already exists.");
    private static final Mapping INVALID_DELEGATION = new Mapping(HttpStatus.UNPROCESSABLE_CONTENT,
            URI.create("/problems/invalid-delegation"), "invalid_delegation",
            "A delegation must name another user and last at most 31 days.", List.of(), Map.of());
    private static final Mapping INSUFFICIENT_CASH = conflict("insufficient-balance", "insufficient_cash",
            "The cash box does not hold enough money.");
    private static final Mapping DUPLICATE_DOCUMENT = conflict("duplicate-document", "duplicate_document",
            "This document is already stored.");
    private static final Mapping DUPLICATE = conflict("duplicate", "duplicate", "This record already exists.");

    // R2b (docs/spec/r2b.md 2.6)
    private static final Mapping TAX_RETURN_OUT_OF_ORDER = conflict("tax-return-out-of-order",
            "tax_return_out_of_order", "An earlier return of this kind is not locked yet.", "returnId",
            "previousReturnId");
    private static final Mapping TAX_RETURN_LOCKED = conflict("tax-return-locked", "tax_return_locked",
            "The tax return is locked.", "returnId");
    private static final Mapping RULESET_EFFECTIVE_DATE = conflict("ruleset-effective-date", "ruleset_effective_date",
            "The ruleset's effective date is retroactive or overlaps the active version.", "rulesetId", "rule");
    private static final Mapping CLOSE_TASK_TRANSITION_REFUSED = conflict("close-task-transition-refused",
            "close_task_transition_refused", "The close task cannot make that move.", "taskId", "rule");
    private static final Mapping INVALID_JOURNAL_LINES = conflict("invalid-journal-lines", "invalid_journal_lines",
            "The journal lines are not balanced.");

    // R2c (docs/spec/r2c.md 6.5)
    private static final Mapping ALLOCATION_NOT_BALANCED = conflict("allocation-not-balanced",
            "allocation_not_balanced", "The landed-cost allocation does not balance.", "rule", "sku");
    private static final Mapping FORECAST_SNAPSHOT_INVALID = conflict("forecast-snapshot-invalid",
            "forecast_snapshot_invalid", "The forecast snapshot is not valid.", "runId", "rule");
    private static final Mapping PAYMENT_ENTRY_INVALID = conflict("payment-entry-invalid", "payment_entry_invalid",
            "The order payment entry is not valid.", "rule", "transactionRef");
    private static final Mapping LANDED_COST_ALREADY_APPLIED = conflict("landed-cost-already-applied",
            "landed_cost_already_applied", "This landed cost has already been applied.");
    private static final Mapping FORECAST_SNAPSHOT_EXISTS = conflict("forecast-snapshot-exists",
            "forecast_snapshot_exists", "A forecast for this date already exists.");
    private static final Mapping REFUND_EXCEEDS_CAPTURE = conflict("refund-exceeds-capture", "refund_exceeds_capture",
            "Refunds exceed the captured amount.");

    private static final Map<String, Mapping> BY_SQLSTATE = Map.ofEntries(
            Map.entry("MZ001", PERIOD_CLOSED),
            Map.entry("MZ002", UNBALANCED_JOURNAL),
            Map.entry("MZ003", OPEN_ITEM_CROSSES_ZERO),
            Map.entry("MZ004", SEGREGATION_OF_DUTIES),
            Map.entry("MZ005", JOURNAL_GENERATION),
            Map.entry("MZ006", ALREADY_REVERSED),
            Map.entry("MZ007", OVER_RECOVERY),
            Map.entry("MZ008", IMMUTABLE),
            Map.entry("MZ009", ALLOCATION_EXCEEDS_OPEN_AMOUNT),
            Map.entry("MZ010", INVALID_TRANSITION),
            Map.entry("MZ011", DOCUMENT_TOTALS_MISMATCH),
            Map.entry("MZ012", BANK_ACCOUNT_NOT_ACTIVE),
            Map.entry("MZ021", TAX_RETURN_OUT_OF_ORDER),
            Map.entry("MZ022", TAX_RETURN_LOCKED),
            Map.entry("MZ023", RULESET_EFFECTIVE_DATE),
            Map.entry("MZ024", CLOSE_TASK_TRANSITION_REFUSED),
            Map.entry("MZ030", ALLOCATION_NOT_BALANCED),
            Map.entry("MZ031", FORECAST_SNAPSHOT_INVALID),
            Map.entry("MZ032", PAYMENT_ENTRY_INVALID));

    /**
     * Constraint violations that mean the same as a custom SQLSTATE (their detail is Postgres's, never parsed). The
     * module constraints are the ledger's {@code journal_event_generation_key} (UNIQUE (business_event_id, generation),
     * MZ005's twin under concurrency) and banking's {@code match_group_no_self_approval} (409 like every
     * segregation-of-duties problem, SPEC 2.5).
     */
    private static final Map<String, Mapping> BY_CONSTRAINT = Map.ofEntries(
            Map.entry("open_item_side_check", OPEN_ITEM_CROSSES_ZERO.withFixed("constraint", "open_item_side_check")),
            Map.entry("journal_reverses_journal_id_key", ALREADY_REVERSED.withFixed("constraint", "journal_reverses_journal_id_key")),
            Map.entry("journal_event_generation_key", JOURNAL_GENERATION.withFixed("constraint", "journal_event_generation_key")),
            Map.entry("exception_item_recovered_check", OVER_RECOVERY.withFixed("constraint", "exception_item_recovered_check")),
            Map.entry("role_grant_no_self_grant", SEGREGATION_OF_DUTIES.withFixed("rule", "self_grant")),
            Map.entry("approval_policy_no_self_approval", SEGREGATION_OF_DUTIES.withFixed("rule", "policy_self_approval")),
            Map.entry("approval_decision_request_id_decided_by_key",
            SEGREGATION_OF_DUTIES.withFixed("rule", "one_decision_per_person")),
            Map.entry("match_group_no_self_approval", SEGREGATION_OF_DUTIES.withFixed("rule", "match_self_approval")),
            // R2a
            Map.entry("bill_vendor_number_unique", DUPLICATE_BILL),
            Map.entry("party_bank_account_one_pending", BANK_CHANGE_PENDING),
            Map.entry("party_bank_account_one_active", INVALID_TRANSITION),
            Map.entry("payment_one_open_advance", OPEN_ADVANCE_EXISTS),
            Map.entry("party_bank_account_verifier_check",
                    SEGREGATION_OF_DUTIES.withFixed("rule", "bank_change_self_verification")),
            Map.entry("party_bank_account_approver_check",
                    SEGREGATION_OF_DUTIES.withFixed("rule", "bank_change_self_approval")),
            Map.entry("payment_run_releaser_check", SEGREGATION_OF_DUTIES.withFixed("rule", "releaser_prepared_run")),
            Map.entry("role_grant_delegation_check", INVALID_DELEGATION),
            Map.entry("money_account_cash_non_negative", INSUFFICIENT_CASH),
            Map.entry("e_invoice_document_uuid_key", DUPLICATE_DOCUMENT),
            Map.entry("e_invoice_document_ksa_number_key", DUPLICATE_DOCUMENT),
            Map.entry("customer_refund_external_key", DUPLICATE),
            // R2b
            Map.entry("close_task_waiver_check", CLOSE_TASK_TRANSITION_REFUSED.withFixed("rule", "waiver_not_approved")),
            Map.entry("recurring_journal_no_self_activation", SEGREGATION_OF_DUTIES.withFixed("rule", "self_activation")),
            Map.entry("recurring_journal_balanced_check", INVALID_JOURNAL_LINES),
            // R2c
            Map.entry("product_cost_landed_source_key", LANDED_COST_ALREADY_APPLIED),
            Map.entry("forecast_run_snapshot_key", FORECAST_SNAPSHOT_EXISTS),
            Map.entry("forecast_run_backtest_key", FORECAST_SNAPSHOT_EXISTS),
            Map.entry("sales_order_payment_check", REFUND_EXCEEDS_CAPTURE));

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Set<String> RESERVED_MEMBERS =
            Set.of("type", "title", "status", "detail", "instance", Problems.CODE, Problems.ERRORS);

    private SqlStateProblems() {
    }

    /** The mapping of a SQLSTATE, or else of a constraint name. */
    public static Optional<Mapping> mappingFor(String sqlState, String constraint) {
        if (sqlState != null && BY_SQLSTATE.containsKey(sqlState)) {
            return Optional.of(BY_SQLSTATE.get(sqlState));
        }
        return Optional.ofNullable(constraint == null ? null : BY_CONSTRAINT.get(constraint));
    }

    /**
     * The problem for a database error found anywhere in the cause chain of {@code failure} (including
     * {@link SQLException#getNextException()} chains), when it is one of the mapped SQLSTATEs or constraints.
     */
    public static Optional<ProblemDetail> problemFor(Throwable failure) {
        Map<Throwable, Boolean> seen = new IdentityHashMap<>();
        for (Throwable t = failure; t != null && seen.put(t, Boolean.TRUE) == null; t = t.getCause()) {
            if (t instanceof SQLException sql) {
                for (SQLException e = sql; e != null && (e == sql || seen.put(e, Boolean.TRUE) == null);
                        e = e.getNextException()) {
                    Optional<ProblemDetail> problem = problemFor(e.getSQLState(), serverField(e, "getConstraint"),
                            serverField(e, "getDetail"));
                    if (problem.isPresent()) {
                        return problem;
                    }
                }
            }
        }
        return Optional.empty();
    }

    /**
     * The problem for a SQLSTATE / constraint name / error detail triple (detail: the JSON a trigger raised, or
     * anything else, which is ignored).
     */
    public static Optional<ProblemDetail> problemFor(String sqlState, String constraint, String detail) {
        return mappingFor(sqlState, constraint).map(mapping -> {
            ProblemDetail problem = Problems.of(mapping.type(), mapping.status(), mapping.code(), mapping.detail());
            if (sqlState != null && BY_SQLSTATE.containsKey(sqlState)) {
                membersFrom(detail, mapping.members()).forEach(problem::setProperty);
            }
            mapping.fixedMembers().forEach((name, value) -> {
                if (!RESERVED_MEMBERS.contains(name)) {
                    problem.setProperty(name, value);
                }
            });
            return problem;
        });
    }

    private static Map<String, Object> membersFrom(String detail, List<String> wanted) {
        Map<String, Object> members = new LinkedHashMap<>();
        if (detail == null || wanted.isEmpty() || !detail.strip().startsWith("{")) {
            return members;
        }
        try {
            JsonNode node = JSON.readTree(detail);
            for (String name : wanted) {
                JsonNode value = node.get(name);
                if (value != null && !value.isNull()) {
                    members.put(name, plain(value));
                }
            }
        } catch (JacksonException e) {
            // not JSON after all: no members
        }
        return members;
    }

    private static Object plain(JsonNode value) {
        if (value.isString()) {
            return value.asString();
        }
        if (value.isNumber()) {
            return value.numberValue();
        }
        if (value.isBoolean()) {
            return value.booleanValue();
        }
        return value;
    }

    /**
     * A field of the server error behind a PostgreSQL driver exception ({@code PSQLException.getServerErrorMessage()}),
     * read reflectively: the driver is a runtime-only dependency.
     */
    private static String serverField(SQLException exception, String getter) {
        try {
            Method serverErrorMessage = exception.getClass().getMethod("getServerErrorMessage");
            Object message = serverErrorMessage.invoke(exception);
            if (message == null) {
                return null;
            }
            Object value = message.getClass().getMethod(getter).invoke(message);
            return value == null ? null : value.toString();
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }

    private static Mapping conflict(String slug, String code, String detail, String... members) {
        return new Mapping(HttpStatus.CONFLICT, URI.create("/problems/" + slug), code, detail, List.of(members),
                Map.of());
    }
}
