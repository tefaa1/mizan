package app.mizan.payables.internal;

import app.mizan.payables.web.BillLineRequest;
import app.mizan.payables.web.BillTransitionRequest;
import app.mizan.payables.web.BillUpsertRequest;
import app.mizan.payables.web.PaymentEventRequest;
import app.mizan.payables.web.PaymentRequest;
import app.mizan.payables.web.PaymentRunTransitionRequest;
import app.mizan.payables.web.PaymentRunUpsertRequest;
import app.mizan.platform.documents.DocumentKind;
import app.mizan.platform.documents.DocumentRef;
import app.mizan.platform.documents.Documents;
import app.mizan.platform.documents.NewDocument;
import app.mizan.platform.web.DomainException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

/** The back-office commands of the payables controllers (B3, B4, B7, B8, B11, B12): DTOs in, services out. */
@Service
public class PayablesCommands {

    private final BillService bills;
    private final RunService runs;
    private final PaymentService payments;
    private final Documents documents;

    PayablesCommands(BillService bills, RunService runs, PaymentService payments, Documents documents) {
        this.bills = bills;
        this.runs = runs;
        this.payments = payments;
        this.documents = documents;
    }

    @Transactional
    public void upsertBill(UUID entityId, UUID id, boolean create, String ifMatch, BillUpsertRequest r,
            MultipartFile attachment) {
        List<BillInput.Line> lines = new ArrayList<>();
        if (r.lines() != null) {
            for (BillLineRequest l : r.lines()) {
                lines.add(new BillInput.Line(l.description(), l.itemCode(), l.sku(), l.quantity(),
                        l.unitPriceMinor(), l.netMinor(), l.taxCode(), l.vatMinor(), l.vatTreatment(), l.accountId(),
                        l.costCenter(), l.expenseCategory(), l.costComponent(), l.receiptDocumentId(), null));
            }
        }
        BillInput in = new BillInput(r.kind(), r.partyId(), r.vendorInvoiceNumber(), r.billDate(), r.receivedOn(),
                r.dueDate(), r.currency(), r.category(), r.description(), r.relatedBillId(), r.advancePaymentId(),
                r.consignmentRef(), null, null, null, lines);
        List<UUID> attachments = new ArrayList<>();
        if (attachment != null && !attachment.isEmpty()) {
            attachments.add(store(entityId, id, attachment, DocumentKind.UPLOAD).id());
        }
        if (create) {
            bills.create(entityId, id, in, "MANUAL", attachments);
        } else {
            if (bills.find(id, false).isEmpty()) {
                throw DomainException.notFound("Bill", id);
            }
            bills.update(id, ifMatch, in, attachments);
        }
    }

    DocumentRef store(UUID entityId, UUID billId, MultipartFile file, DocumentKind kind) {
        try {
            return documents.store(new NewDocument(entityId, kind, "bill", billId, null,
                    file.getOriginalFilename() == null ? "attachment" : file.getOriginalFilename(),
                    file.getContentType() == null ? "application/octet-stream" : file.getContentType(), null),
                    file.getBytes());
        } catch (IOException e) {
            throw DomainException.badRequest("upload_failed", "The file could not be read.");
        }
    }

    public void billTransition(UUID id, String ifMatch, BillTransitionRequest r) {
        bills.transition(id, ifMatch, r.to(), r.reason() != null ? r.reason() : r.note(),
                Boolean.TRUE.equals(r.acknowledgeDuplicates()));
    }

    public void upsertRun(UUID entityId, UUID id, boolean create, String ifMatch, PaymentRunUpsertRequest r) {
        if (create) {
            runs.propose(entityId, id, r.moneyAccountId(), r.valueDate(), r.horizonBusinessDays());
        } else {
            runs.adjust(id, ifMatch, r.excludePaymentIds(), r.excludeBillIds());
        }
    }

    public void runTransition(UUID id, String ifMatch, PaymentRunTransitionRequest r) {
        runs.transition(id, ifMatch, r.to(), r.fileSha256(), r.reason());
    }

    public UUID requestPayment(UUID entityId, PaymentRequest r) {
        String key = r.allocations() == null || r.allocations().isEmpty() ? null : r.allocations().get(0).openItemKey();
        String account = r.allocations() == null || r.allocations().isEmpty() ? null
                : r.allocations().get(0).accountKey();
        return payments.request(entityId, r.kind(), r.method(), r.partyId(), r.currency(), r.amountMinor(),
                r.purpose(), r.neededBy(), key, account);
    }

    public void paymentEvent(UUID id, String ifMatch, PaymentEventRequest r) {
        payments.event(id, ifMatch, r.type(), r.occurredOn(), r.amountMinor(), r.moneyAccountId(), r.reason());
    }
}
