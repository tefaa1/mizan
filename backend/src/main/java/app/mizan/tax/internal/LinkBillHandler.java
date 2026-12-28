package app.mizan.tax.internal;

import app.mizan.platform.jobs.JobHandler;
import app.mizan.tax.LinkBill;
import app.mizan.tax.TaxJobs;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** {@code tax.link-bill} (r2a 5.1): sets {@code bill_id} only from null or to the same value. */
@Component
class LinkBillHandler implements JobHandler {

    private static final Logger log = LoggerFactory.getLogger(LinkBillHandler.class);

    private final EInvoiceRows rows;
    private final JsonMapper json;

    LinkBillHandler(EInvoiceRows rows, JsonMapper json) {
        this.rows = rows;
        this.json = json;
    }

    @Override
    public String type() {
        return TaxJobs.LINK_BILL;
    }

    @Override
    public void handle(JsonNode payload) {
        LinkBill job = json.treeToValue(payload, LinkBill.class);
        if (!rows.linkBill(job.documentId(), job.billId())) {
            log.warn("Document {} is linked to another bill; {} not linked", job.documentId(), job.billId());
        }
    }
}
