package app.mizan.ledger.internal;

import app.mizan.ledger.BusinessEventDraft;
import app.mizan.ledger.BusinessEventTypes;
import app.mizan.ledger.BusinessEvents;
import app.mizan.ledger.ManualJournalApproved;
import app.mizan.ledger.web.ManualJournalLine;
import app.mizan.ledger.web.ManualJournalRequest;
import app.mizan.ledger.web.ManualJournalSubmission;
import app.mizan.platform.approvals.ApprovalDecision;
import app.mizan.platform.approvals.ApprovalRef;
import app.mizan.platform.approvals.ApprovalRequestView;
import app.mizan.platform.approvals.ApprovalSubjectHandler;
import app.mizan.platform.approvals.ApprovalSubjectTypes;
import app.mizan.platform.approvals.Approvals;
import app.mizan.platform.approvals.OpenApproval;
import app.mizan.platform.audit.AuditLog;
import app.mizan.platform.entity.EntityContext;
import app.mizan.platform.entity.LegalEntity;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.money.Money;
import app.mizan.platform.security.CurrentUser;
import app.mizan.platform.security.Permission;
import app.mizan.platform.web.DomainException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Manual journals (r2b 6.1 L1, 4.2): validated, period-checked and sent to a MANUAL_JOURNAL approval; the approval
 * submits {@code ManualJournalApproved}, which the system ruleset posts as an ADJUSTMENT journal.
 */
@Service
public class ManualJournals implements ApprovalSubjectHandler {

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final EntityContext entities;
    private final CurrentUser user;
    private final Approvals approvals;
    private final BusinessEvents events;
    private final AuditLog audit;

    ManualJournals(JdbcClient jdbc, JsonMapper json, EntityContext entities, CurrentUser user, Approvals approvals,
            BusinessEvents events, AuditLog audit) {
        this.jdbc = jdbc;
        this.json = json;
        this.entities = entities;
        this.user = user;
        this.approvals = approvals;
        this.events = events;
        this.audit = audit;
    }

    /** L1. */
    @Transactional
    public ManualJournalSubmission submit(ManualJournalRequest request) {
        LegalEntity entity = entities.requireEntity();
        if (request == null || request.documentDate() == null || request.lines() == null) {
            throw unprocessable("invalid_request", "documentDate and lines are required.", Map.of());
        }
        String description = request.description() == null ? "" : request.description().strip();
        if (description.length() < 5 || description.length() > 200) {
            throw unprocessable("invalid_request", "The description has 5 to 200 characters.", Map.of());
        }
        String currency = request.currency() == null ? entity.functionalCurrency() : request.currency();
        if (!currency.matches("[A-Z]{3}")) {
            throw unprocessable("invalid_request", "The currency is an ISO 4217 code.", Map.of());
        }
        if (request.lines().size() < 2 || request.lines().size() > 50) {
            throw unprocessable("invalid_request", "A manual journal has 2 to 50 lines.", Map.of());
        }
        long debit = 0;
        long credit = 0;
        List<ManualJournalApproved.Line> lines = new ArrayList<>();
        Map<UUID, Account> accounts = accounts(entity.id());
        for (int i = 0; i < request.lines().size(); i++) {
            ManualJournalLine l = request.lines().get(i);
            if (l.amountMinor() <= 0 || !("DEBIT".equals(l.side()) || "CREDIT".equals(l.side()))) {
                throw unprocessable("invalid_request", "Line " + (i + 1) + ": side DEBIT or CREDIT, amount above 0.",
                        Map.of("line", i + 1));
            }
            Account a = l.accountId() == null ? null : accounts.get(l.accountId());
            if (a == null) {
                throw unprocessable("account_not_found", "Line " + (i + 1) + ": unknown account.", Map.of("line", i + 1));
            }
            if (!a.postable() || !a.active()) {
                throw unprocessable("account_not_postable", "Account " + a.code() + " is not postable.",
                        Map.of("line", i + 1, "accountCode", a.code()));
            }
            if (a.control()) {
                throw unprocessable("control_account_not_allowed", "Account " + a.code()
                        + " is a control account; its items move only through their own documents.",
                        Map.of("line", i + 1, "accountCode", a.code()));
            }
            boolean tagged = l.taxRole() != null || l.taxKey() != null;
            if (tagged && (l.taxCode() == null || l.taxCode().isBlank() || l.taxKey() == null
                    || l.taxKey().length() < 3 || l.taxKey().length() > 200
                    || !("BASE".equals(l.taxRole()) || "TAX".equals(l.taxRole())))) {
                throw unprocessable("invalid_tax_tag", "Line " + (i + 1)
                        + ": a tax tag needs taxCode, taxRole (BASE or TAX) and taxKey.", Map.of("line", i + 1));
            }
            if ("DEBIT".equals(l.side())) {
                debit = Math.addExact(debit, l.amountMinor());
            } else {
                credit = Math.addExact(credit, l.amountMinor());
            }
            lines.add(new ManualJournalApproved.Line(a.code(), l.side(), l.amountMinor(), l.description(),
                    tagged ? l.taxCode() : (l.taxCode() == null || l.taxCode().isBlank() ? null : l.taxCode()),
                    tagged ? l.taxRole() : null, tagged ? l.taxKey() : null));
        }
        if (debit != credit) {
            throw unprocessable("unbalanced_journal_request", "Debits " + debit + " and credits " + credit
                    + " differ.", Map.of("debitMinor", debit, "creditMinor", credit));
        }
        Target target = target(entity.id(), request.documentDate());
        UUID subjectId = Ids.newId();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("documentDate", request.documentDate().toString());
        payload.put("description", description);
        payload.put("currency", currency);
        payload.put("targetPeriodId", target.id().toString());
        payload.put("targetPeriodCode", target.code());
        payload.put("lines", lines);
        ApprovalRef ref = approvals.open(new OpenApproval(entity.id(), ApprovalSubjectTypes.MANUAL_JOURNAL, subjectId,
                user.userId(), new Money(debit, currency), "Manual journal: " + description,
                json.valueToTree(payload)));
        audit.recordForEntity(entity.id(), "journal.manual_submitted", "approval_request",
                ref.requestId().toString(), "Submitted a manual journal for approval",
                Map.of("totalMinor", debit, "currency", currency, "periodCode", target.code(),
                        "lineCount", lines.size()));
        return new ManualJournalSubmission(ref.requestId(), ref.state().name(), target.id(), target.code(), debit,
                currency);
    }

    // ------------------------------------------------------------------ approval subject

    @Override
    public String subjectType() {
        return ApprovalSubjectTypes.MANUAL_JOURNAL;
    }

    @Override
    public Permission defaultPermission() {
        return Permission.JOURNALS_APPROVE;
    }

    @Override
    public void beforeDecision(ApprovalRequestView request, UUID deciderId, ApprovalDecision decision) {
        target(request.entityId(), LocalDate.parse(request.payload().path("documentDate").asString()));
    }

    @Override
    public void onApproved(ApprovalRequestView request, UUID finalApproverId) {
        JsonNode p = request.payload();
        List<ManualJournalApproved.Line> lines = new ArrayList<>();
        for (JsonNode l : p.path("lines")) {
            lines.add(new ManualJournalApproved.Line(l.path("accountCode").asString(), l.path("side").asString(),
                    l.path("amountMinor").longValue(), text(l, "description"), text(l, "taxCode"), text(l, "taxRole"),
                    text(l, "taxKey")));
        }
        LocalDate date = LocalDate.parse(p.path("documentDate").asString());
        ManualJournalApproved event = new ManualJournalApproved(request.id(), date, p.path("description").asString(),
                p.path("currency").asString(), lines, request.makerId(), finalApproverId);
        UUID eventId = events.submit(BusinessEventDraft.of(request.entityId(),
                BusinessEventTypes.MANUAL_JOURNAL_APPROVED, date, "ledger", "approval_request", request.id(), event));
        audit.recordForEntity(request.entityId(), "journal.manual_approved", "approval_request",
                request.id().toString(), "Manual journal approved; it will post as an ADJUSTMENT journal",
                Map.of("businessEventId", eventId.toString()));
    }

    @Override
    public void onRejected(ApprovalRequestView request, UUID deciderId, String reason) {
        audit.recordForEntity(request.entityId(), "journal.manual_rejected", "approval_request",
                request.id().toString(), "Manual journal rejected", Map.of("reason", reason == null ? "" : reason));
    }

    // ------------------------------------------------------------------ helpers

    record Account(String code, boolean postable, boolean active, boolean control) {
    }

    record Target(UUID id, String code) {
    }

    private Map<UUID, Account> accounts(UUID entityId) {
        Map<UUID, Account> out = new HashMap<>();
        jdbc.sql("select id, code, is_postable, is_active, is_control from ledger.account where entity_id = :e")
                .param("e", entityId)
                .query(rs -> {
                    out.put(rs.getObject("id", UUID.class), new Account(rs.getString("code"),
                            rs.getBoolean("is_postable"), rs.getBoolean("is_active"), rs.getBoolean("is_control")));
                });
        return out;
    }

    /** {@code ledger.fn_assert_period_accepts}: MZ001 becomes 409 /problems/period-closed (SqlStateProblems). */
    private Target target(UUID entityId, LocalDate date) {
        jdbc.sql("""
                        select id, code from ledger.fiscal_period
                        where entity_id = :e and kind = 'REGULAR' and :d between start_date and end_date
                          and status = 'CLOSED'
                        """).param("e", entityId).param("d", date)
                .query((rs, n) -> new Target(rs.getObject("id", UUID.class), rs.getString("code"))).optional()
                .ifPresent(closed -> {
                    throw new DomainException(java.net.URI.create("/problems/period-closed"), "period_closed",
                            "The period " + closed.code() + " is closed; date the journal in an open period.",
                            HttpStatus.CONFLICT, Map.of("periodId", closed.id(), "periodCode", closed.code()));
                });
        UUID periodId = jdbc.sql("select ledger.fn_assert_period_accepts(:e, :d)")
                .param("e", entityId).param("d", date).query(UUID.class).optional().orElse(null);
        if (periodId == null) {
            throw unprocessable("period_not_found", "No period covers " + date + ".", Map.of("documentDate", date));
        }
        String code = jdbc.sql("select code from ledger.fiscal_period where id = :id").param("id", periodId)
                .query(String.class).single();
        return new Target(periodId, code);
    }

    private static String text(JsonNode node, String member) {
        JsonNode v = node.get(member);
        return v == null || v.isNull() ? null : v.asString();
    }

    static DomainException unprocessable(String code, String message, Map<String, ?> members) {
        return new DomainException(code, message, HttpStatus.UNPROCESSABLE_CONTENT, members);
    }
}
