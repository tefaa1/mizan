package app.mizan.close.internal;

import static app.mizan.platform.tenancy.TestTenants.asSystem;
import static app.mizan.platform.tenancy.TestTenants.owner;
import static org.assertj.core.api.Assertions.assertThat;

import app.mizan.payables.PayablesFixture;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.jobs.JobHandler;
import app.mizan.platform.jobs.TestJobRunners;
import app.mizan.platform.tenancy.PlatformDataTest;
import app.mizan.postingrules.PostingRulesets;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** M16 of the R2 review: the close compares the payables subledger with the ledger's open items. */
@PlatformDataTest
class ApAdvancesTieIT {

    @Autowired
    MockMvc mvc;

    @Autowired
    ApplicationContext context;

    @Autowired
    PlatformTransactionManager transactionManager;

    @Test
    void aScheduledPaymentDoesNotOpenADifferenceAndARealOneIsFound() throws Exception {
        PayablesFixture f = new PayablesFixture(mvc, context);
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        asSystem(tx, f.sandbox.tenantId(), s -> {
            context.getBean(PostingRulesets.class).installSystemRulesets(f.sandbox.entityId());
            return null;
        });
        UUID bill = Ids.newId();
        f.approve(f.submitBill(bill));
        JobHandler posting = context.getBeansOfType(JobHandler.class).values().stream()
                .filter(h -> h.type().equals("ledger.post-events")).findFirst().orElseThrow();
        while (TestJobRunners.runDue(context, posting) > 0) {
            // drain
        }
        f.proposeRun(Ids.newId());
        assertThat(PayablesFixture.state("bill", bill)).isEqualTo("SCHEDULED");

        assertThat(check(tx, f).status()).as("the item moves at release, not when a run takes the bill")
                .isEqualTo("PASS");

        owner().sql("update payables.bill set settled_externally_minor = 100 where id = :id").param("id", bill)
                .update();
        CloseCheck.Outcome broken = check(tx, f);
        assertThat(broken.status()).isEqualTo("FAIL");
        assertThat(broken.evidence()).singleElement().extracting(CloseCheck.Evidence::id).isEqualTo(bill.toString());
    }

    private CloseCheck.Outcome check(TransactionTemplate tx, PayablesFixture f) {
        CloseCheck check = context.getBeansOfType(CloseCheck.class).values().stream()
                .filter(c -> c.key().equals("ap_advances_tie")).findFirst().orElseThrow();
        LocalDate end = LocalDate.of(2027, 12, 31);
        return asSystem(tx, f.sandbox.tenantId(), s -> check.run(new CloseCheck.Context(f.sandbox.tenantId(),
                f.sandbox.entityId(), "EG01", "EG", null, null, "2027-12", LocalDate.of(2027, 12, 1), end, end, null)));
    }
}
