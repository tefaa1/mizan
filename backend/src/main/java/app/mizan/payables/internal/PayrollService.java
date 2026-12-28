package app.mizan.payables.internal;

import app.mizan.intake.StatementKind;
import app.mizan.intake.StatementPublished;
import app.mizan.ledger.BusinessEventDraft;
import app.mizan.ledger.BusinessEvents;
import app.mizan.payables.PayrollImported;
import app.mizan.payables.PayrollSuperseded;
import app.mizan.platform.party.Party;
import app.mizan.tax.TaxPaymentRequest;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

/**
 * Payroll journal import (r2a 4.2 PayrollImported, 5.1 {@code payables.process-payroll}) and tax payment requests
 * ({@code payables.request-tax-payment}, R2b's VAT and WHT returns).
 *
 * <p>Payroll statement lines carry their amounts in {@code payload}: {@code costCenter, grossMinor, employeeSiMinor,
 * employerSiMinor, salaryTaxMinor, netMinor} (one line per employee or per cost center; decision recorded in
 * docs/spec/r2-pay-notes.md).
 */
@Service
public class PayrollService {

    private static final Logger log = LoggerFactory.getLogger(PayrollService.class);

    private final PaySupport s;
    private final BusinessEvents events;
    private final PaymentService payments;

    PayrollService(PaySupport s, BusinessEvents events, PaymentService payments) {
        this.s = s;
        this.events = events;
        this.payments = payments;
    }

    @Transactional
    public void process(StatementPublished published) {
        if (published.kind() != StatementKind.PAYROLL) {
            return;
        }
        UUID entityId = published.entityId();
        Map<String, Object> st = s.jdbc.sql("""
                        select period_end, statement_date, currency from intake.v_statement where id = :id""")
                .param("id", published.statementId()).query().singleRow();
        LocalDate periodEnd = st.get("period_end") != null ? ((java.sql.Date) st.get("period_end")).toLocalDate()
                : ((java.sql.Date) st.get("statement_date")).toLocalDate();
        String currency = (String) st.get("currency");
        String period = YearMonth.from(periodEnd).toString();
        if (published.supersedesStatementId() != null) {
            supersede(entityId, published.supersedesStatementId(), published.statementId(), period);
        }
        Map<String, long[]> byCenter = new LinkedHashMap<>();
        long gross = 0;
        long empSi = 0;
        long erSi = 0;
        long tax = 0;
        long net = 0;
        for (String payload : s.jdbc.sql("""
                        select payload::text from intake.v_statement_line where statement_id = :id order by line_no""")
                .param("id", published.statementId()).query(String.class).list()) {
            JsonNode p = s.read(payload);
            long g = p.path("grossMinor").asLong();
            long es = p.path("employeeSiMinor").asLong();
            long rs = p.path("employerSiMinor").asLong();
            long t = p.path("salaryTaxMinor").asLong();
            long n = p.path("netMinor").asLong();
            if (g != n + es + t) {
                throw PaySupport.unprocessable("payroll_not_balanced", "A payroll line does not balance.");
            }
            long[] c = byCenter.computeIfAbsent(p.path("costCenter").asString("OPS"), k -> new long[2]);
            c[0] += g;
            c[1] += rs;
            gross += g;
            empSi += es;
            erSi += rs;
            tax += t;
            net += n;
        }
        int payDay = s.entitySection(entityId, "payables").path("payrollPayDay").asInt(3);
        int taxDay = s.entitySection(entityId, "payables").path("payrollTaxDueDay").asInt(15);
        YearMonth next = YearMonth.from(periodEnd).plusMonths(1);
        LocalDate payDate = next.atDay(Math.min(payDay, next.lengthOfMonth()));
        LocalDate taxDue = next.atDay(Math.min(taxDay, next.lengthOfMonth()));
        List<PayrollImported.CostCenter> centers = byCenter.entrySet().stream()
                .map(e -> new PayrollImported.CostCenter(e.getKey(), e.getValue()[0], e.getValue()[1])).toList();
        events.submit(BusinessEventDraft.of(entityId, "PayrollImported", periodEnd, "payables", "statement",
                published.statementId(), new PayrollImported(published.statementId(), period, periodEnd, payDate,
                        currency, gross, empSi, erSi, tax, net, centers)));
        taxPayment(entityId, "SI-AUTH", "SI:" + period, "SOCIAL_INSURANCE_PAYABLE", empSi + erSi, currency, taxDue,
                "Social insurance " + period);
        taxPayment(entityId, "ETA", "SALTAX:" + period, "SALARY_TAX_PAYABLE", tax, currency, taxDue,
                "Salary tax " + period);
        s.auditSystem(entityId, "payroll.imported", "statement", published.statementId(), "Payroll " + period,
                PaySupport.data("grossMinor", gross, "netMinor", net));
    }

    void supersede(UUID entityId, UUID oldStatementId, UUID newStatementId, String period) {
        boolean paid = s.jdbc.sql("""
                        select exists (select 1 from payables.v_payment_allocation
                                       where entity_id = :e
                                         and payment_state in ('SCHEDULED', 'SENT', 'PRESENTED', 'CLEARED')
                                         and open_item_key in (:k1, :k2, :k3))""")
                .param("e", entityId).param("k1", "PAYROLL:" + period).param("k2", "SI:" + period)
                .param("k3", "SALTAX:" + period).query(Boolean.class).single();
        if (paid) {
            throw PaySupport.conflict("payroll_paid", "This payroll is already being paid.");
        }
        for (PaymentRow p : s.jdbc.sql(PaymentRow.SELECT + """
                         where p.entity_id = :e and p.kind = 'TAX' and p.state in ('REQUESTED', 'APPROVED')
                          and p.run_id is null and (p.allocations -> 0 ->> 'openItemKey') in (:k2, :k3)
                        order by p.number for update of p""")
                .param("e", entityId).param("k2", "SI:" + period).param("k3", "SALTAX:" + period)
                .query(PaymentRow::map).list()) {
            payments.cancelRequest(p, "Payroll " + period + " was imported again");
        }
        events.submit(BusinessEventDraft.of(entityId, "PayrollSuperseded", s.today(), "payables", "statement",
                oldStatementId, new PayrollSuperseded(oldStatementId, newStatementId, period)));
    }

    private void taxPayment(UUID entityId, String authorityCode, String key, String accountKey, long amount,
            String currency, LocalDate due, String purpose) {
        if (amount <= 0) {
            return;
        }
        Optional<Party> authority = s.parties.findByCode(authorityCode);
        if (authority.isEmpty()) {
            log.warn("No authority party {}: tax payment for {} not requested", authorityCode, key);
            return;
        }
        if (exists(entityId, key)) {
            return;
        }
        payments.request(entityId, "TAX", "TRANSFER", authority.get().id(), currency, amount, purpose, due, key,
                accountKey, false);
    }

    private boolean exists(UUID entityId, String key) {
        return s.jdbc.sql("""
                        select exists (select 1 from payables.payment where entity_id = :e and kind = 'TAX'
                                         and state <> 'CANCELLED' and (allocations -> 0 ->> 'openItemKey') = :k)""")
                .param("e", entityId).param("k", key).query(Boolean.class).single();
    }

    /** {@code payables.request-tax-payment} (R2b): idempotent on the return's open item. */
    @Transactional
    public void requestTaxPayment(TaxPaymentRequest r) {
        if (r.amountMinor() <= 0 || exists(r.entityId(), r.openItemKey())) {
            return;
        }
        payments.request(r.entityId(), "TAX", "TRANSFER", r.authorityPartyId(), r.currency(), r.amountMinor(),
                r.returnKind() + " return " + r.periodCode(), r.dueOn(), r.openItemKey(), r.accountSystemKey(),
                false);
    }
}
