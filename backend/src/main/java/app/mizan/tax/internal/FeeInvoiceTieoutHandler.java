package app.mizan.tax.internal;

import app.mizan.platform.jobs.JobHandler;
import app.mizan.tax.FeeInvoiceTieoutRequest;
import app.mizan.tax.TaxJobs;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** {@code tax.fee-invoice-tieout} (r2b 5): raises FEE_INVOICE_MISMATCH drafts; never confirms a match. */
@Component
class FeeInvoiceTieoutHandler implements JobHandler {

    private final TaxEvidence evidence;
    private final JsonMapper json;

    FeeInvoiceTieoutHandler(TaxEvidence evidence, JsonMapper json) {
        this.evidence = evidence;
        this.json = json;
    }

    @Override
    public String type() {
        return TaxJobs.FEE_INVOICE_TIEOUT;
    }

    @Override
    public void handle(JsonNode payload) {
        FeeInvoiceTieoutRequest job = json.treeToValue(payload, FeeInvoiceTieoutRequest.class);
        evidence.raiseMismatches(job.entityId(), job.keyMonth());
    }
}
