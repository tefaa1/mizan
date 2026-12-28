package app.mizan.payables;

import static app.mizan.payables.PayablesFixture.CLERK;
import static app.mizan.payables.PayablesFixture.TREASURY;
import static app.mizan.payables.PayablesFixture.state;
import static app.mizan.platform.tenancy.TestTenants.owner;
import static app.mizan.platform.tenancy.TestTenants.xsrf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import app.mizan.platform.TestSandbox;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.tenancy.PlatformDataTest;
import com.jayway.jsonpath.JsonPath;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * Bill to released cheque (r2a 10 tour steps 4-5 in small): a supplier bill coded, submitted and approved through the
 * platform's decisions endpoint, a payment run proposed with 1% WHT on the net, submitted (auto-approved under the
 * policy ceiling), the cheque list generated, the preparer refused at release (segregation of duties), release
 * without step-up refused, and a stepped-up treasurer releasing against the file's hash.
 */
@PlatformDataTest
class PayablesFlowIT {

    @Autowired
    MockMvc mvc;

    @Autowired
    ApplicationContext context;

    PayablesFixture f;

    @BeforeEach
    void setUp() {
        f = new PayablesFixture(mvc, context);
    }

    @Test
    void billToReleasedCheque() throws Exception {
        UUID billId = Ids.newId();
        String approval = f.submitBill(billId);
        f.approve(approval);
        assertThat(state("bill", billId)).isEqualTo("APPROVED");

        UUID runId = Ids.newId();
        MvcResult proposed = f.proposeRun(runId);
        String run = proposed.getResponse().getContentAsString();
        assertThat((Integer) JsonPath.read(run, "$.paymentCount")).as(run).isEqualTo(1);
        // WHT 1% on the net 26,500.00 = 265.00; cheque 30,210.00 - 265.00
        assertThat((Integer) JsonPath.read(run, "$.chequeTotalMinor")).isEqualTo(3021000 - 26500);
        assertThat(state("bill", billId)).isEqualTo("SCHEDULED");

        String[] generated = f.generate(runId, proposed.getResponse().getHeader("ETag"));
        assertThat(state("payment_run", runId)).isEqualTo("FILE_GENERATED");
        String etag = generated[0];
        String sha = generated[1];
        assertThat(sha).hasSize(64);

        // the preparer may not release their own run
        String body = "{\"to\": \"RELEASED\", \"fileSha256\": \"%s\"}".formatted(sha);
        MvcResult sod = mvc.perform(post("/api/payment-runs/" + runId + "/transitions")
                        .contentType(MediaType.APPLICATION_JSON).content(body).header("If-Match", etag)
                        .with(f.sandbox.asSteppedUp(TestSandbox.ACCOUNTANT, CLERK)).with(xsrf()))
                .andReturn();
        assertThat(sod.getResponse().getStatus()).isEqualTo(409);
        assertThat(sod.getResponse().getContentAsString()).contains("segregation_of_duties");

        // the treasurer must step up first (r2a 6.1)
        f.transition(runId, etag, body, f.sandbox.as(TestSandbox.TREASURER, TREASURY), 403);
        f.transition(runId, etag, body, f.sandbox.asSteppedUp(TestSandbox.TREASURER, TREASURY), 200);
        assertThat(state("payment_run", runId)).isEqualTo("RELEASED");
        String payment = owner().sql("select state || ':' || cheque_number from payables.payment where run_id = :r")
                .param("r", runId).query(String.class).single();
        assertThat(payment).isEqualTo("SENT:100241");

        MvcResult aging = mvc.perform(get("/api/payables/reports/ap-aging")
                .with(f.sandbox.as(TestSandbox.TREASURER, TREASURY))).andReturn();
        assertThat(aging.getResponse().getStatus()).as(aging.getResponse().getContentAsString()).isEqualTo(200);
    }
}
