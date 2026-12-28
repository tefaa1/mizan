package app.mizan.payables.internal;

import app.mizan.payables.SendRemittanceAdvice;
import app.mizan.platform.documents.DocumentKind;
import app.mizan.platform.documents.DocumentRef;
import app.mizan.platform.documents.Documents;
import app.mizan.platform.documents.NewDocument;
import app.mizan.platform.money.Money;
import app.mizan.platform.outbox.EmailMessage;
import app.mizan.platform.outbox.Outbox;
import app.mizan.platform.party.Party;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** Remittance advice (r2a 5.1 {@code payables.send-remittance-advice}, portal Q4 {@code advice}). */
@Service
public class RemittanceService {

    private final PaySupport s;
    private final PaymentService payments;
    private final Documents documents;
    private final Outbox outbox;

    RemittanceService(PaySupport s, PaymentService payments, Documents documents, Outbox outbox) {
        this.s = s;
        this.payments = payments;
        this.documents = documents;
        this.outbox = outbox;
    }

    static String subjectKey(UUID paymentId) {
        return "payables.advice:" + paymentId;
    }

    /** {@code {lines[{reference, billDate, gross, discount, wht, whtTaxCode, whtBase, netPaid}], totals, documentId}}. */
    ObjectNode advice(PaymentRow p) {
        ObjectNode out = s.object();
        ArrayNode lines = out.putArray("lines");
        long gross = 0;
        long discount = 0;
        long wht = 0;
        for (JsonNode a : s.read(p.allocations())) {
            ObjectNode l = lines.addObject();
            String reference = payments.keyLabel(a.path("openItemKey").asString());
            LocalDate billDate = null;
            if (a.hasNonNull("billId")) {
                Optional<java.util.Map<String, Object>> b = s.jdbc.sql("""
                                select coalesce(vendor_invoice_number, number) as ref, bill_date, number
                                from payables.bill where id = :id""")
                        .param("id", UUID.fromString(a.get("billId").asString())).query().listOfRows().stream()
                        .findFirst();
                if (b.isPresent()) {
                    reference = (String) b.get().get("ref");
                    billDate = ((java.sql.Date) b.get().get("bill_date")).toLocalDate();
                    l.put("billNumber", (String) b.get().get("number"));
                }
            }
            long amount = a.path("amountMinor").asLong();
            long d = a.path("discountMinor").asLong(0);
            long w = a.path("whtMinor").asLong(0);
            l.put("reference", reference).put("billDate", billDate == null ? null : billDate.toString())
                    .put("grossMinor", amount).put("discountMinor", d).put("whtMinor", w)
                    .put("whtTaxCode", a.path("whtTaxCode").asString(null))
                    .put("whtBaseMinor", a.hasNonNull("whtBaseMinor") ? a.get("whtBaseMinor").asLong() : null)
                    .put("netPaidMinor", amount - d - w);
            gross += amount;
            discount += d;
            wht += w;
        }
        out.putObject("totals").put("grossMinor", gross).put("discountMinor", discount).put("whtMinor", wht)
                .put("netPaidMinor", gross - discount - wht).put("currency", p.currency());
        documents.findBySubjectKey(subjectKey(p.id()))
                .ifPresentOrElse(ref -> out.put("documentId", ref.id().toString()), () -> out.putNull("documentId"));
        return out;
    }

    @Transactional
    public void send(SendRemittanceAdvice job) {
        if (documents.findBySubjectKey(subjectKey(job.paymentId())).isPresent()) {
            return;
        }
        PaymentRow p = payments.require(job.paymentId(), false);
        if (p.partyId() == null) {
            return;
        }
        Party party = s.party(p.partyId());
        ObjectNode advice = advice(p);
        StringBuilder text = new StringBuilder();
        text.append("Remittance advice / إشعار سداد\n").append(s.entity(p.entityId()).nameEn()).append('\n')
                .append("Payment ").append(p.number()).append(" to ").append(party.nameEn()).append(", ")
                .append(p.method()).append(p.chequeNumber() != null ? " cheque " + p.chequeNumber() : "")
                .append(", released ").append(p.releasedOn()).append("\n\n");
        for (JsonNode l : advice.get("lines")) {
            text.append(l.path("reference").asString()).append("  ")
                    .append(Money.of(l.path("grossMinor").asLong(), p.currency()).format());
            if (l.path("whtMinor").asLong() != 0) {
                text.append("  withholding ").append(l.path("whtTaxCode").asString()).append(' ')
                        .append(Money.of(l.path("whtMinor").asLong(), p.currency()).format());
            }
            text.append('\n');
        }
        text.append("\nNet paid: ").append(Money.of(p.amountMinor(), p.currency()).format()).append('\n');
        DocumentRef ref = documents.store(new NewDocument(p.entityId(), DocumentKind.PRINT, "payment", p.id(),
                subjectKey(p.id()), "remittance-" + p.number() + ".txt", "text/plain", advice),
                text.toString().getBytes(StandardCharsets.UTF_8));
        if (party.email() != null && !party.email().isBlank()) {
            outbox.queueEmail(new EmailMessage(p.entityId(), List.of(party.email()),
                    "Remittance advice " + p.number(), text.toString(), List.of(ref), "payment", p.id()));
        }
        s.auditSystem(p.entityId(), "payment.advice_sent", "payment", p.id(), "Remittance advice for " + p.number(),
                PaySupport.data("documentId", ref.id()));
    }
}
