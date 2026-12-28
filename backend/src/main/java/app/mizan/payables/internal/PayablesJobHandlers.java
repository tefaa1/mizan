package app.mizan.payables.internal;

import app.mizan.banking.ItemsMatched;
import app.mizan.banking.ItemsUnmatched;
import app.mizan.intake.StatementPublished;
import app.mizan.platform.jobs.JobHandler;
import app.mizan.payables.SendRemittanceAdvice;
import app.mizan.tax.ReceivedDocumentParsed;
import app.mizan.tax.ReceivedDocumentStatusChanged;
import app.mizan.tax.TaxPaymentRequest;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The jobs payables handles (r2a 5.1); each one is idempotent. */
final class PayablesJobHandlers {

    private PayablesJobHandlers() {
    }

    @Component
    static class PaymentsMatched implements JobHandler {
        private final PaymentService payments;
        private final JsonMapper json;

        PaymentsMatched(PaymentService payments, JsonMapper json) {
            this.payments = payments;
            this.json = json;
        }

        @Override
        public String type() {
            return "payables.payments-matched";
        }

        @Override
        public void handle(JsonNode payload) {
            payments.matched(json.treeToValue(payload, ItemsMatched.class));
        }
    }

    @Component
    static class PaymentsUnmatched implements JobHandler {
        private final PaymentService payments;
        private final JsonMapper json;

        PaymentsUnmatched(PaymentService payments, JsonMapper json) {
            this.payments = payments;
            this.json = json;
        }

        @Override
        public String type() {
            return "payables.payments-unmatched";
        }

        @Override
        public void handle(JsonNode payload) {
            payments.unmatched(json.treeToValue(payload, ItemsUnmatched.class));
        }
    }

    @Component
    static class CreateDraftBill implements JobHandler {
        private final BillService bills;
        private final app.mizan.platform.jobs.JobQueue jobs;
        private final JsonMapper json;

        CreateDraftBill(BillService bills, app.mizan.platform.jobs.JobQueue jobs, JsonMapper json) {
            this.bills = bills;
            this.jobs = jobs;
            this.json = json;
        }

        @Override
        public String type() {
            return "payables.create-draft-bill";
        }

        @Override
        public void handle(JsonNode payload) {
            ReceivedDocumentParsed doc = json.treeToValue(payload, ReceivedDocumentParsed.class);
            var billId = bills.draftFromDocument(doc);
            jobs.enqueue("tax.link-bill", new app.mizan.tax.LinkBill(doc.entityId(), doc.documentId(), billId));
        }
    }

    @Component
    static class EvidenceChanged implements JobHandler {
        private final BillService bills;
        private final JsonMapper json;

        EvidenceChanged(BillService bills, JsonMapper json) {
            this.bills = bills;
            this.json = json;
        }

        @Override
        public String type() {
            return "payables.evidence-changed";
        }

        @Override
        public void handle(JsonNode payload) {
            bills.evidenceChanged(json.treeToValue(payload, ReceivedDocumentStatusChanged.class));
        }
    }

    @Component
    static class ProcessPayroll implements JobHandler {
        private final PayrollService payroll;
        private final JsonMapper json;

        ProcessPayroll(PayrollService payroll, JsonMapper json) {
            this.payroll = payroll;
            this.json = json;
        }

        @Override
        public String type() {
            return "payables.process-payroll";
        }

        @Override
        public void handle(JsonNode payload) {
            payroll.process(json.treeToValue(payload, StatementPublished.class));
        }
    }

    @Component
    static class RequestTaxPayment implements JobHandler {
        private final PayrollService payroll;
        private final JsonMapper json;

        RequestTaxPayment(PayrollService payroll, JsonMapper json) {
            this.payroll = payroll;
            this.json = json;
        }

        @Override
        public String type() {
            return "payables.request-tax-payment";
        }

        @Override
        public void handle(JsonNode payload) {
            payroll.requestTaxPayment(json.treeToValue(payload, TaxPaymentRequest.class));
        }
    }

    @Component
    static class RemittanceAdvice implements JobHandler {
        private final RemittanceService advice;
        private final JsonMapper json;

        RemittanceAdvice(RemittanceService advice, JsonMapper json) {
            this.advice = advice;
            this.json = json;
        }

        @Override
        public String type() {
            return "payables.send-remittance-advice";
        }

        @Override
        public void handle(JsonNode payload) {
            advice.send(json.treeToValue(payload, SendRemittanceAdvice.class));
        }
    }
}
