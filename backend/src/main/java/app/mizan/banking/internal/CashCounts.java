package app.mizan.banking.internal;

import app.mizan.platform.money.BalanceGuards;
import app.mizan.banking.CashCountVarianceApproved;
import app.mizan.ledger.BusinessEventDraft;
import app.mizan.ledger.BusinessEvents;
import app.mizan.platform.approvals.ApprovalRequestView;
import app.mizan.platform.approvals.ApprovalSubjectHandler;
import app.mizan.platform.approvals.ApprovalSubjectTypes;
import app.mizan.platform.approvals.Approvals;
import app.mizan.platform.approvals.OpenApproval;
import app.mizan.platform.audit.Actor;
import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.money.Money;
import app.mizan.platform.security.Permission;
import app.mizan.platform.web.DomainException;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Cash counts (r2a 2.7 [A5], 7.6): a published CASH_COUNT statement of a cash box. Under the box's row lock the book is
 * {@code cash_balance_minor}; a non-zero variance opens a CASH_VARIANCE approval (amount = |variance|) whose approval
 * submits {@code CashCountVarianceApproved} and moves the cash balance by the variance in the same transaction.
 */
@Component
class CashCounts implements ApprovalSubjectHandler {

    /** The count as banking reads it. */
    record Count(UUID statementId, UUID entityId, String number, String accountCode, LocalDate countedOn,
            long countedMinor, UUID uploadedBy) {
    }

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final AuditLog audit;
    private final Approvals approvals;
    private final BusinessEvents events;
    private final BalanceGuards balances;

    CashCounts(JdbcClient jdbc, JsonMapper json, AuditLog audit, Approvals approvals, BusinessEvents events,
            BalanceGuards balances) {
        this.jdbc = jdbc;
        this.json = json;
        this.audit = audit;
        this.approvals = approvals;
        this.events = events;
        this.balances = balances;
    }

    /** Processes one count; returns the variance (0 when balanced or already processed). */
    @Transactional
    long process(UUID statementId) {
        Count c = jdbc.sql("""
                        select s.id, s.entity_id, s.statement_ref, s.account_ref, s.statement_date,
                               coalesce((s.computed_totals ->> 'countedMinor')::bigint, s.computed_net_minor, 0) as counted,
                               f.uploaded_by
                        from intake.v_statement s
                        left join intake.v_import_file f on f.id = s.import_file_id
                        where s.id = :id and s.kind = 'CASH_COUNT'
                        """)
                .param("id", statementId)
                .query((rs, n) -> new Count(rs.getObject("id", UUID.class), rs.getObject("entity_id", UUID.class),
                        rs.getString("statement_ref"), rs.getString("account_ref"), Sql.date(rs, "statement_date"),
                        rs.getLong("counted"), rs.getObject("uploaded_by", UUID.class)))
                .optional().orElseThrow(() -> DomainException.notFound("statement", statementId));
        boolean seen = jdbc.sql("""
                        select count(*) from public.v_approval_request
                        where subject_type = 'CASH_VARIANCE' and subject_id = :s
                        """).param("s", statementId).query(Long.class).single() > 0;
        if (seen) {
            return 0;
        }
        Map<String, Object> box = jdbc.sql("""
                        select id, code, currency, custodian_user_id, cash_balance_minor
                        from banking.money_account
                        where entity_id = :e and code = :code and kind = 'CASH_BOX'
                        for update
                        """)
                .param("e", c.entityId()).param("code", c.accountCode())
                .query().listOfRows().stream().findFirst().orElse(null);
        if (box == null) {
            throw DomainException.conflict("money_account_not_found", "No cash box " + c.accountCode()
                    + " receives count " + c.number() + ".");
        }
        UUID accountId = (UUID) box.get("id");
        String currency = ((String) box.get("currency")).trim();
        long book = ((Number) box.get("cash_balance_minor")).longValue();
        long variance = c.countedMinor() - book;
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("moneyAccountId", accountId.toString());
        data.put("statementRef", c.number());
        data.put("countedMinor", c.countedMinor());
        data.put("bookMinor", book);
        data.put("varianceMinor", variance);
        Actor actor = c.uploadedBy() == null ? Actor.system() : Actor.human(c.uploadedBy());
        audit.recordForEntity(c.entityId(), actor, "cash.counted", "statement", c.statementId().toString(),
                "Counted " + Money.of(c.countedMinor(), currency).format() + " in " + c.accountCode()
                        + (variance == 0 ? " (balanced)" : ", variance " + variance), data);
        if (variance != 0) {
            ObjectNode payload = json.createObjectNode();
            payload.put("moneyAccountId", accountId.toString());
            payload.put("statementRef", c.number());
            payload.put("countedMinor", c.countedMinor());
            payload.put("bookMinor", book);
            payload.put("varianceMinor", variance);
            payload.put("countedOn", c.countedOn() == null ? null : c.countedOn().toString());
            UUID maker = c.uploadedBy() != null ? c.uploadedBy() : (UUID) box.get("custodian_user_id");
            approvals.open(new OpenApproval(c.entityId(), ApprovalSubjectTypes.CASH_VARIANCE, c.statementId(), maker,
                    Money.of(Math.abs(variance), currency), "Cash count " + c.number() + " variance "
                    + Money.of(variance, currency).format(), payload));
        }
        return variance;
    }

    @Override
    public String subjectType() {
        return ApprovalSubjectTypes.CASH_VARIANCE;
    }

    @Override
    public Permission defaultPermission() {
        return Permission.CASHVARIANCE_APPROVE;
    }

    @Override
    @Transactional
    public void onApproved(ApprovalRequestView request, UUID finalApproverId) {
        UUID accountId = UUID.fromString(request.payload().get("moneyAccountId").asString());
        long variance = request.payload().get("varianceMinor").asLong();
        Map<String, Object> box = jdbc.sql("""
                        select code, currency, ledger_account_id from banking.money_account where id = :id for update
                        """).param("id", accountId).query().singleRow();
        String code = (String) box.get("code");
        String currency = ((String) box.get("currency")).trim();
        LocalDate countedOn = request.payload().hasNonNull("countedOn")
                ? LocalDate.parse(request.payload().get("countedOn").asString()) : null;
        if (countedOn == null) {
            countedOn = jdbc.sql("select statement_date from intake.v_statement where id = :s")
                    .param("s", request.subjectId()).query(LocalDate.class).single();
        }
        String number = request.payload().get("statementRef").asString();
        events.submit(new BusinessEventDraft(request.entityId(), "CashCountVarianceApproved",
                "CashCountVarianceApproved:" + request.subjectId(), countedOn, "banking", "statement",
                request.subjectId(), new CashCountVarianceApproved(request.subjectId(), number, accountId,
                (UUID) box.get("ledger_account_id"), countedOn, variance)));
        balances.move(request.entityId(), CashBoxBalances.key(code), variance, currency, number);
        audit.recordForEntity(request.entityId(), Actor.human(finalApproverId), "cash.variance_approved", "statement",
                request.subjectId().toString(), "Approved the variance " + Money.of(variance, currency).format()
                        + " of count " + number, Map.of("varianceMinor", variance));
    }

    @Override
    public void onRejected(ApprovalRequestView request, UUID deciderId, String reason) {
        audit.recordForEntity(request.entityId(), Actor.human(deciderId), "cash.variance_rejected", "statement",
                request.subjectId().toString(), "Rejected the variance of count "
                        + request.payload().path("statementRef").asString(""),
                Map.of("reason", reason == null ? "" : reason));
    }
}
